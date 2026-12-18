# 架构与兼容性边界

## 核心原则

本模组不再替换 `LevelChunkSection`。每个区块槽位原有的 section 对象、Lithium `SectionData` 和方块变化监听器都保持原身份，只替换 section 内部的 `states` 或 `biomes` 引用。

这样既保留 Lithium 以对象身份和世界位置维护的追踪关系，又能去掉大量内容相同的 palette、storage 与辅助对象。

## 独立折叠条件

方块与群系独立检查；任何一侧不满足条件都不会妨碍另一侧共享。

方块容器只有在以下条件全部满足时折叠：

1. section 的运行时类型恰好是原版 `LevelChunkSection`；
2. `hasOnlyAir()` 为真；
3. 4096 个状态为同一个原版默认状态：`AIR`、`CAVE_AIR` 或 `VOID_AIR`。

群系容器只有在以下条件全部满足时折叠：

1. section 的运行时类型恰好是原版 `LevelChunkSection`；
2. 64 个群系单元指向同一个群系键；
3. 该群系存在于当前服务端的动态群系注册表中。

零位 palette 可以常数时间确认；非零位 palette 分别最多扫描 4096 个方块或 64 个群系单元。高度和 section 索引始终通过区块/世界访问器计算，不假定原版世界高度。

## 共享池上界

共享池按群系注册表对象隔离。每个注册表会立即建立 3 个空气方块容器，并按需为实际遇到的均匀群系建立容器。

每次遍历区块的 section 数组时，直到确认第一个可共享的方块或群系容器才获取共享池，后续段复用同一引用。已经全部共享或没有合格容器时，整次扫描跳过注册表查找和全局锁。单段延迟折叠也先验证空气状态。池内用 `ConcurrentHashMap` 保存群系容器，命中时直接读取，首次遇到某个群系时用 `computeIfAbsent` 创建。

若注册表共有 `B` 个群系，则共享 `ImmutablePalettedContainer` 的理论上界是 `B + 3`，而不是 section 数量。通常同一服务端的多个维度使用同一个动态注册表，因此也能跨维度复用。

## 方块写路径

完整路径如下：

1. `LevelChunkMixin` 在 `LevelChunk#setBlockState` 的 `HEAD` 调用 `prepareBlockWrite`。
2. 原版若发现 section 纯为空气且新状态仍是任意空气，会直接返回，不会触碰 palette。
3. 对真正可能写入的非空气状态，本模组取消该 section 的待折叠任务；若 `states` 是共享容器，则用 `copy()` 换成普通可变容器。
4. 同时复制当前 section 自己的 Lithium `countsByFlag` 与 `randomTickableBlocksByY` 数组，之后原版/Lithium 可以按原路径更新它们。
5. 原版完成方块、计数、高度图、光照和监听器通知。
6. `RETURN` 处若新状态是三种受支持空气之一，且 section 已经只含空气，则加入延迟折叠队列。
7. 连续 200 tick 未被非空气写入后，队列重新确认 4096 个状态确实同一种，再换回共享容器。每个世界每 tick 最多检查 64 个有效且已加载的候选，无论成功或失败都占用检查预算；另外最多弹出 256 个候选，限制无效/未加载位置的处理开销。

没有实际改变方块的 `LevelChunk#setBlockState` 返回 null，不安排重新折叠。返回值钩子使用 `ModifyReturnValue`，保留原返回值并避免创建额外的返回回调对象。

待折叠任务同时存放在按 section 位置索引的 `Long2ObjectOpenHashMap` 和按“到期时间、section 位置”排序的 `TreeSet` 中。同一位置最多一个任务；取消不存在的任务只查索引，取消有效任务通过索引取得原节点后以 `O(log n)` 从有序集合中删除，不遍历全部任务，也不留下失效节点。相同到期时间的不同 section 会分别保留，最后一个任务取消后立即释放该世界的队列。

另外，`LevelChunkSection#setBlockState` 的五参数底层重载在 `HEAD` 也有一层通用写时复制保护。它覆盖 `ImposterProtoChunk#getSection()` 暴露 backing section 后的直接写入，以及绕过 `LevelChunk#setBlockState` 但仍使用原版 section API 的模组写入。同值写入不会解冻；只有共享容器中的值确实要变化时才复制。这里不负责按位置安排重新折叠，因为脱离所属区块的 section 本身没有世界坐标。

整个过程不会替换 `LevelChunkSection`，所以无需调用 Lithium 的 `onChunkSectionInvalidated`，也无需维护额外的占位 section 回调表。

## 群系写路径

`LevelChunkSection#fillBiomesFromNoise` 原本就会对当前只读容器调用 `recreate()`、写入一个新的可变容器，再替换 `biomes` 字段。因此共享群系容器不需要在写入前主动解冻。

`ChunkAccess#fillBiomesFromNoise` 返回后，本模组扫描完整 `LevelChunk` 的群系；每个重新变成均匀群系的 section 都会指向对应共享容器。方块容器不参与这次扫描。

## Lithium

每个 section 继续拥有独立的 `LithiumSectionData.SectionData` 与 `ChunkSectionChangeCallback`。共享的只有在不可变空气状态下不会变化的两组数组：

- 方块标志计数 `short[] countsByFlag`；
- 随机刻 mini-section 计数 `byte[] randomTickableBlocksByY`。

写时复制会先克隆这两组数组，再允许 Lithium 的原始写路径修改。因此监听器不会失效，追踪器也不会因为 section 身份变化而丢失或重绑。

项目仍精确依赖 Lithium 0.21.4；升级 Lithium 前必须重新审查这些内部接口。

## `ImposterProtoChunk` 与 C2ME

`ImposterProtoChunk` 是完整 `LevelChunk` 的包装器，但它在调用 `ProtoChunk`/`ChunkAccess` 父构造器时仍会先创建一整套自己的 section 数组。随后它覆盖 `getSections()` 并返回所包装 `LevelChunk` 的数组；当 `allowWrites=false` 时，`getSection(int)` 却返回父类那套 backing section。因而只沿虚方法 `getSections()` 扫描，会永久漏掉这一份真实占堆的隐藏数组。

本模组在 `ImposterProtoChunk` 构造完成后，通过 `ChunkAccess.sections` 的 accessor 直接取得 backing 数组，绕过 `getSections()` 覆盖，并只折叠这套数组的内部容器。所包装的 `LevelChunk` 仍走原有完整区块路径。若 backing section 后续经 `getSection(int)` 被直接写入，上述 `LevelChunkSection#setBlockState` 通用保护会先解冻；群系原生写路径仍通过 `recreate()` 建立可变容器。

C2ME 0.3.6.0 在完整区块状态中长期保留 `new ImposterProtoChunk(levelChunk, false)`，所以这部分兼容会直接回收 C2ME 所保留包装器的重复 palette/storage。C2ME 自己对 Lithium 的兼容主要处理区块可访问状态追踪；本模组不替换 section 身份，也不触发或绕开该追踪器。真正的 `ProtoChunk` 仍原样保留，异步生成期不参与折叠。

## 不可变容器

`ImmutablePalettedContainer` 允许读取、序列化、`copy()` 和 `recreate()`；`set`、`getAndSet`、`getAndSetUnchecked` 仅允许同值写入，`onResize` 与 `read` 一律拒绝。`copy()`/`recreate()` 返回普通可变 `PalettedContainer`，并创建独立 palette：原版 `SingleValuePalette.copy()` 返回自身，仅调用父类 `copy()` 会让副本的 `read()` 污染共享原件。

直接调用 `LevelChunkSection#setBlockState` 已由通用写时复制保护覆盖。进一步取得 `getStates()` 后直接修改 palette，或通过反射/Unsafe 写私有字段，仍不属于兼容写路径；异常是有意的失败保护，防止一次非法写入污染所有共享该容器的区块。

## 高度图去重

遍历一个完整区块的高度图时，先将当前数据与上一份已共享存储比较。位宽、元素数和打包数组内容全部相同时，直接复用该存储。其余情况仍由全局弱池按内容去重。这个临时引用只在本次遍历中使用，不影响弱池回收、写时复制以及保存和发包时的快照隔离。

## 生命周期与并发边界

- 折叠只针对服务端 `LevelChunk` 及其 `ImposterProtoChunk` 包装器自己的 backing sections；真正的 `ProtoChunk` 不修改，因此不会介入原版或 C2ME 的并行生成阶段。
- 待折叠队列按 `ServerLevel` 隔离，在世界卸载时清除；服务端停止时同时清空共享池。
- 折叠仅处理原版 `LevelChunkSection`。方块和群系容器分别检查，各自仅在具体类型为原版 `PalettedContainer` 时参与共享，以保留其他模组容器的读写行为。
- 动态维度通过实际 `ServerLevel` 的注册表、高度与 section 数组处理。
- 客户端、集成服务端、反射/Unsafe 私有字段写入以及绕过原版区块 API 的直接 palette 写入不在支持范围内。

## 已执行验证

POI 稀疏缓存的结构、回归测试与兼容性边界见 [POI_STORAGE.md](POI_STORAGE.md)。它不修改方块容器、光照数据或 POI 磁盘格式。

2026-11-20 的九场景对照验证了三类空气、方块写时复制、均匀群系、包装器的独立 backing 数组、延迟折叠预算，以及高度图与 POI 的保存重载。各组同时加载 Lithium、C2ME、FerriteCore、ServerCore 和本地 Polymer lithium-compat。完整的功能断言、联合 retained size 和 MSPT 见 [实现、兼容性与性能报告](BENCHMARK.md)。
