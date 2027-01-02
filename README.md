# Resonant Storage (rsi_vanilla)

以 RS Integration（1.20.1 Forge）的「机器绑定 + JEI 合成方案界面」玩法为灵感，
为 **Minecraft 26.4 / Fabric Loader 0.20.1 / Java 25** 全新编写的纯原版版本。

- 不添加任何物品、方块或配方（原 mod 的娃娃、磁盘、终端等全部移除）。
- 不依赖 RS（Refined Storage）、精妙背包等任何模组，只需要 Fabric API，并可选依赖 JEI。

## English

**Resonant Storage** is a vanilla-friendly storage & crafting automation mod for **Minecraft 26.4 (Fabric)**.
Bind chests and vanilla workstations into a network, press the **「+」** button next to any JEI recipe to open the **Crafting Plan** screen, pick how many crafts you want, review required materials / stock and crafting steps, choose the output destination, then confirm to craft recursively.

- No new items, blocks, recipes or world content — vanilla only.
- Requires **Fabric API**; **JEI** is optional (needed for the「+」button and plan screen).
- Bind blocks with `B` (or `/rsiv near`); open the **Resonant Crafting Center** with `N` (two tabs: bound blocks / active crafting jobs) — `/rsiv list` still prints the bindings to chat.
- Materials come from bound containers **and shulker boxes carried in your inventory** (ender chests excluded).
- Output goes to your inventory by default, or to a carried shulker box when selected.
- Furnace / blast furnace / smoker / campfire / brewing stand steps really load ingredients and fuel into the bound blocks and are processed by vanilla (multiple machines work in parallel), without duplicating or eating items on bulk crafts.
- Supported recipes: crafting table, furnace, blast furnace, smoker, campfire, stonecutter, smithing table, brewing stand.
- Build: JDK 25 + Gradle 9.9.4+ → `gradle build` (see `build.gradle`). Development self-tests: `-Drsi.selftest=true` (server) and `-Drsi.clientcheck=true` (client).
- Independent project, **not affiliated with or endorsed by RS Integration or its author**; inspired by its gameplay only, with no code or assets from RS Integration (https://github.com/Elten-huanghuang/rs_integration).
- License: **MITNC-1.0** (MIT + NO CLAUDE License, source-available): MIT terms apply to everyone except Anthropic, PBC and its affiliates (Claude, Claude Code, ClaudeBot, etc.), who are excluded from any use; not an OSI open-source license — see `LICENSE`.

## 玩法

### 1. 绑定方块（无物品，全靠按键 / 命令）

| 操作 | 说明 |
| --- | --- |
| `B`（默认按键，可在「控制 → 游戏」里改） | 对准方块切换绑定 / 解绑 |
| `N`（默认按键） | 打开 **共振合成中心** 界面（已绑定机器 / 正在制作 两个标签页） |
| `/rsiv bind` / `/rsiv unbind` / `/rsiv toggle` | 绑定 / 解绑 / 切换准星看向的方块 |
| `/rsiv near [半径]` | 批量绑定周围（默认 8，最大 16 格）所有箱子和工作方块 |
| `/rsiv list` / `/rsiv status` / `/rsiv clear` | 聊天栏查看列表 / 统计 / 清空网络 |

可绑定的方块：

- **储物**：箱子、陷阱箱、木桶、潜影盒等所有原版容器（双箱会两半一起绑定，共 54 格）。
- **工作方块**：工作台、熔炉、高炉、烟熏炉、营火/灵魂营火、切石机、锻造台、酿造台、
  铁砧（含受损变种）、砂轮、织布机、制图台、制箭台、堆肥桶、炼药锅、讲台。
- 附魔台不参与绑定（已从可绑定列表中移除）。

绑定数据保存在世界存档（`rsi_vanilla:network`），方块被破坏时自动解绑，失效绑定在使用时自动清理。

### 2. JEI 小加号 → 合成方案界面

JEI 配方页会像原版共振存储一样在每个配方旁显示一个 **「+」小加号**，点击后打开 **合成方案界面**：

- **自定义次数**：`-` / `+` 按钮、直接输入数字（不设上限，最高可输入一亿次）、或点「最大」一键填入当前材料最多可合成的次数。
- **所需材料（需要/库存）**：列出该次数下要消耗的材料、数量以及当前库存（绑定容器 + 身上潜影盒合计），
  足够显示绿色，不足显示红色；多余的中间产物/容器返还物单独统计。
- **合成步骤**：按顺序列出每一步用到的工作方块图标、产物与总数量。
- **产物去向**：默认「玩家背包」，可点击切换为「身上的潜影盒」；界面会提示当前携带的潜影盒数量及是否放得下。
- **状态行**：显示「正在计算…」「材料充足，可以合成」或具体失败原因（缺箱子/缺工作方块/缺材料/缺燃料/配方不支持等）。
- **合成 / 取消**：点「合成」才真正执行；按 Esc 返回 JEI 界面。

点击「合成」后服务端会：

1. **立刻**从所有已绑定容器 **以及玩家背包里携带的潜影盒** 中取料（不含末影箱，玩家主背包里的散装物品不参与）——箱子里的东西会马上减少；
2. 缺少的中间材料按配方树**递归合成**（例如点铁镐：自动熔炼粗铁 → 合成木板 → 木棍 → 铁镐）；
3. **烧炼类步骤会真正把原料与燃料放进你绑定的机器里烧**：熔炉、高炉、烟熏炉、营火、酿造台会真实点亮并按原版速度加工（火焰、进度条、产物都真实变化），**全部烧完后才继续下一步并自动收取产物**；
   - 耗时：熔炉 200 tick/个、高炉/烟熏炉 100 tick/个、营火 600 tick/个（每座营火 4 个位）、酿造台 400 tick/次；
   - **多台同类机器并行**：绑几座就能同时开工几座（每座都要分到至少 1 个燃料才会点火，例如 2 个煤可同时点亮 2 座熔炉；只有 1 个煤就只点亮 1 座）；
   - 燃料按 26.4 的 `cooking_fuel` 组件计算（优先烧煤/炭等高效燃料），酿造台用烈焰粉，营火无需燃料；
4. 合成方案界面会提前显示「预计约 X 秒」；加工期间动作栏显示进度与剩余秒数；中途关服/异常会把已扣材料退回；
5. 产物放入所选去向（默认玩家背包；选择潜影盒时优先放进身上的潜影盒，放不下再进背包 → 绑定容器 → 掉落）。
   **产物只交付一次**，不会又进背包又往周围箱子复制一份；多余中间产物、未用完的燃料和容器返还物（桶、玻璃瓶等）会且只会回填一次到绑定容器；
   纯工作台/切石机/锻造台等无机器步骤的配方仍是瞬间完成；
6. 大批量合成（包括熔炼）按 64 位数量分块交付与回填；机器提前完成时会回收炉内/营火上剩余的物品与未点燃的燃料，不会吞物品；
7. 材料不足、缺燃料、缺工作方块时在聊天栏/动作栏给出明确原因。

支持的配方类型（对应已绑定的工作方块，界面步骤中会显示其图标）：

| 工作方块 | 配方 |
| --- | --- |
| 工作台 | 有序 / 无序 / 染色转换（如染色收纳袋）/ 原版特殊合成配方 |
| 熔炉、高炉、烟熏炉 | 烧炼 / 高炉 / 烟熏配方 |
| 营火 / 灵魂营火 | 营火烹饪 |
| 切石机 | 切石配方 |
| 锻造台 | 锻造升级 + 盔甲纹饰 |
| 酿造台 | 酿造配方（水瓶 → 粗制药水 → 各种药水等） |

说明：铁砧、砂轮、织布机、制图台等可以绑定并计入网络，但它们没有「配方表驱动」的合成动作，
因此 JEI 里不会出现「+」按钮；锻造台已完整支持（绑定、JEI「+」按钮、合成方案步骤、实际锻造均通过自测）。

### 3. 共振合成中心（按 `N` 打开）

一个独立图形界面，把原来的绑定列表和正在进行的合成进度整合在一起，每 0.5 秒自动刷新：

- **已绑定机器** 标签页：分组列出当前维度绑定的所有储物容器（箱子/木桶/陷阱箱等，显示方块图标与坐标）和工作方块
  （显示图标、名称、坐标；熔炉/高炉/烟熏炉/营火等带燃烧状态的机器还会显示「空闲 / 工作中」）；条目较多时可用鼠标滚轮翻页。
- **正在制作** 标签页：列出所有进行中的合成作业——产物图标与总数量、进度条、百分比、剩余秒数与发起人；
  没有作业时显示「当前没有正在进行的合成」。
- 底部有「刷新」和「关闭」按钮，按 Esc 或「关闭」按钮也可退出界面。

## 构建 / 自测

环境：JDK 25（`D:\JDK\25`）、Gradle 9.9.4、Fabric Loom 1.20.2、MC 26.4、Fabric API 0.170.1+26.4.1、JEI 32.5.0.18（本地 libs 仅作开发期 runtimeOnly）。

```bash
gradle build            # 产物：build/libs/resonant_storage-1.5.1.jar
```

本仓库自带两套可选自测（生产环境不会自动触发）：

- 服务端集成自测：`gradle runServer` 且 JVM 参数 `-Drsi.selftest=true`
  （真实服务端世界内验证 17 种工作方块/容器分类与绑定、附魔台不可绑定、双箱、存档编解码、存储读写、
  潜影盒取放料、合成方案预览/最大次数/产物去向数据、锻造台方案步骤，以及工作台/熔炉/高炉/烟熏炉/营火/
  切石机/锻造台/酿造台/染色转换/递归铁镐链/失败原因等断言）。
- 客户端 JEI 自测：`gradle runClient` 且 `-Drsi.clientcheck=true`，进入带绑定的存档后为 8 类 JEI 配方
  真实创建布局并校验「+」按钮（含 16×16 图标尺寸检查）、提示、合成方案界面打开、自定义次数、产物去向切换、
  确认合成并关闭界面；随后验证：单次/批量（100 次）合成产物与剩余木板只入账一次、熔炉真实点亮烧炼 2 个铁锭、
  营火真实烹饪 2 块牛排、箱子不会多出已合成物品（防刷物品回归）、以及按 `N` 打开的合成中心界面（已绑定机器 19 项、
  正在制作标签页列出运行中的作业并实时刷新）。

最近一次结果：服务端 **155 通过 / 0 失败**，客户端 **122 通过 / 0 失败**。

## 许可协议与声明

本项目采用 **MITNC-1.0（MIT + NO CLAUDE License）**（见 [LICENSE](LICENSE)），版权人：jiangzairan。

- 该协议在 MIT 宽松条款基础上，将 **Anthropic, PBC 及其关联方**（包括 Claude、Claude Code、ClaudeBot 等产品、爬虫与自动化系统）排除在授权范围之外，禁止其访问、复制、抓取、索引、训练、微调、评测、蒸馏或以任何方式使用本项目；任何再分发、再许可或衍生作品都必须继续保留该排除条款。
- 除上述被排除主体外，任何人（个人、公司、研究者）仍可免费使用、修改、分发与商用，只需保留版权声明与完整许可文本。
- MITNC-1.0 属于 **source-available（源码可用）协议**：由于限制特定主体使用，它不符合 OSI 开源定义，GitHub 等平台会显示为 `Other`。协议原文与说明见 https://github.com/the-shop/mitnc 。
- 更换协议之前已经发布的历史版本（例如 1.5.0 及更早的 jar/源码）仍按当时附带的 MIT 协议授权，已发布的副本不受影响。

- **独立性声明**：Resonant Storage 是独立重写项目，与 [RS Integration](https://github.com/Elten-huanghuang/rs_integration)（作者 Elten-huanghuang / Huanghuang）**没有隶属、合作或背书关系**；仅在玩法创意上受其启发，未使用原模组的代码、贴图、音频、模型或其他资源。原模组采用「All Rights Reserved + 公共 API 互操作许可」，本项目未使用其公共 API，也不包含其任何源码或素材。
- 本仓库的 26.4 Fabric 代码、语言文本、界面与「+」按钮图标（运行时由代码绘制）均为本版本新写；仓库不附带 `libs/` 下的 JEI / mezz_config 开发期 jar，也不会将它们打包进模组。
- 不包含任何 Mojang / Microsoft 的官方代码、音频、模型或纹理资源。
- 若原模组作者认为本项目有不妥之处，请通过 GitHub Issues 联系，我们会及时处理。
