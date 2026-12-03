# Kizuna's Meridian Mod Framework

面向 Minecraft 的通用身体与经脉模组框架。基础模组管理部位、肌肉、器官、经脉、真元、寿命及其存档；功法附属 JAR 通过公开接口提供配方、运行模板、学习来源与表现。

**当前状态：基础数据、Protobuf 查询与变更、寿命推进、经脉/器官批次运输、组织能力与做功、器官单批次配方、内存原子事务参考已实现。** 运输支持共享吞吐、容量预留和阻塞恢复；加工输入、产物、损耗与死亡释放共用权威账本，具备授权、版本、去重及私有策略接口。连续流、肌肉真元增益/攻击、实际宿主调度/实体死亡、网络、Fabric 模组、磁盘持久化和具体功法内容仍未实现。实现与接入边界以 [Wiki](docs/wiki/Home.md) 为准，0.x API 将继续通过契约测试和文档冻结。

[Wiki 首页](https://github.com/Kizunad/Kizuna-Meridian-Mod-Framework/wiki) · [本地文档](docs/wiki/Home.md) · [实施路线](docs/wiki/Roadmap.md) · [许可证](LICENSE)

## 目标与边界

- **独立基础模组**：不依赖 Bong 源码，身体与寿命数据由框架统一持有，宿主只通过公开契约接入。
- **功法独立扩展**：基础模组负责运行机制，具体流派、配方和传承内容属于附属 JAR；官方基础功法也走相同接口。
- **单机与服务端**：目标支持 Fabric 单机、Bong 及其他服务端；实现语言不限，通过统一 Protobuf 契约接入，每具身体只有一个权威执行方。
- **模块化生物**：人体是构型之一，其他生物通过部位、组织、器官、经脉与连接模板组合。
- **简易操作与 3D 内景规划**：基础入口选择来源、目标与配方来引导真元；独立 3D 经脉世界 Addon 尚属规划，拟提供内景铺带与多方块交互，并共用同一运行规则。
- **权威存档与校验**：寿命、伤势、局部真元和成长不由客户端或功法包另建账本；额外反作弊只提供服务端扩展接口。

首个客户端与单机适配目标为 **Minecraft 26.2 / Fabric / Java 25 / owo-lib**。服务端核心可用 Java、Rust 或其他支持该 Protobuf 契约的语言实现，不要求共享 Rust 库或使用 JNI。各实现遵守相同消息语义与行为验收；传输、身份认证及世界接入由宿主提供，Protobuf 本身不执行身体规则。

窗口与通用交互参考 [Kizuna's Inventory UI Framework](https://github.com/Kizunad/Kizuna-Inventory-UI-Framework)，框架化边界参考 [Kizuna's Botany Framework](https://github.com/Kizunad/Kizuna-Botany-Framework)。本仓库未复制它们的运行时源码或资源。

工程按 `client/`、`server/`、`fabric/` 三个 Gradle 子项目组织，`shared/` 存放共用 Protobuf 定义；`fabric/` 是 Fabric 模组 `meridian_framework`，提供 `/meridian` [指令注册点](docs/wiki/Commands.md)。当前客户端产物只包含生成消息，身体计算和请求处理位于服务端；目录与接入状态见[架构与职责](docs/wiki/Architecture.md)。

## 文档入口

| 关注点 | 文档 |
|---|---|
| 核心、客户端、宿主和附属包的分工 | [架构与职责](docs/wiki/Architecture.md) |
| 已实现数据类型、字段单位和校验范围 | [基础数据定义](docs/wiki/Data-Definitions.md) |
| 寿命、年龄、身体状态与存档所有权 | [身体数据与持久化](docs/wiki/Body-and-Persistence.md) |
| 经脉、真元、六境与成长设计 | [经脉与真元](docs/wiki/Meridian-and-Qi.md) |
| 为框架编写功法附属 JAR | [功法扩展](docs/wiki/Technique-Addons.md) |
| 简易经脉操作与 3D 内景规划 | [经脉操作与 3D Addon](docs/wiki/Inner-World.md) |
| Fabric 单机和 Bong 的接入边界 | [宿主接入](docs/wiki/Host-Integration.md) |
| 全部 `/meridian` 指令与登记方式 | [指令](docs/wiki/Commands.md) |
| 请求、校验和私有反作弊接口 | [协议与安全扩展](docs/wiki/Protocol-and-Security.md) |
| 版本、缺包、升级和发布 | [兼容性](docs/wiki/Compatibility.md) |

## 当前可运行的检查

文档检查需要 Python 3.10 或更新版本，无第三方 Python 依赖；数据层测试需要本机安装 JDK 25；Gradle 守护进程同样运行在 JDK 25 上，由 `gradle/gradle-daemon-jvm.properties` 指定，Gradle 自动查找本机已安装的 JDK 25。Gradle Wrapper 使用 9.8.0，首次运行会下载 Gradle 和测试依赖。

```bash
python3 scripts/wiki.py check

./gradlew test
```

前者检查文档结构与链接，后者聚合两端测试，目前整体回归位于 `server/src/test/java/`。指令注册点的 GameTest 运行 `./gradlew :fabric:runGametest`。

完整 Java 构建运行 `./gradlew build`，分别生成客户端和服务端库 JAR，并执行查询/变更授权、并发与重试、原子回滚、回执恢复及协议产物检查。构建路径和单端命令见[协议与构建](docs/wiki/Protocol-and-Security.md)。跨语言查询已完成一次性验证，临时脚本已移除；本次变更尚无其他语言宿主验证，范围见[宿主接入](docs/wiki/Host-Integration.md)。

Wiki 正文唯一编辑来源为 `docs/wiki/`，发布方式见[文档维护](docs/wiki/Documentation.md)。

## 参与开发

其他 Kizuna 仓按目录名互相找依赖，本仓的 `scripts/workspace.gradle` 和 `scripts/assembly.json` 是这套约定的来源。不用维护者的 kz 脚本也能构建和测试：`scripts/siblings.py` 会克隆缺的兄弟仓并编好编译要读的 JAR，做法见 [CONTRIBUTING.md](CONTRIBUTING.md)。

## 友情链接

- [经脉导书（MeridianGuide）](https://github.com/JiYe9178/MeridianGuide)：JiYe9178 写的客户端玩家指南。进世界按 J 翻阅修炼入门、医疗与伤势、身体与真元、行走江湖；只装在客户端，服务器不用装。

## 许可

原创代码与文档采用 **[PolyForm Noncommercial 1.0.0](LICENSE)**，只允许该许可证规定的用途。商业用途需另行获得权利人的授权。

这是公开可读的 source-available 项目，不声明为 OSI 开源许可。附属模组、整合包与服务端分发仍须遵守适用条款；第三方内容保留原有许可，见 [NOTICE](NOTICE) 和[第三方说明](THIRD_PARTY_NOTICES.md)。
