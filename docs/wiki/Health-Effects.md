# 伤害、治疗与主动疲劳恢复

`DamageResolution.meridian_injuries` 可提供唯一经脉ID与 `LEAKING` / `SEVERED`。经脉没有HP，不复用器官HP；框架在既有健康事务中验证目标与伤势只能加重，并中断失能的开脉。可信活动也复用此结算器，人体周天过猛和脾过载的具体触发条件属于Human。

状态：Protobuf 契约、可信宿主入口、独立 HP 变更、主动疲劳恢复、单次死亡保护、部位 HP 上限变更及内存原子事务已实现。原版战斗、治疗和物品副作用由宿主及独立附属接入；框架不提供人体伤害算法。

## 复活事务

`ReviveBody` 由可信健康入口处理，只接受 `dead=true`。部位、组织和器官 HP 恢复至各自上限的至少 10%，原本较高的保留；具有力量、爆发功率或耐力容量的组织疲劳置为定义上限，被动组织和器官疲劳保留。当前模型没有独立流血或骨折字段，经脉 `INTACT / LEAKING / SEVERED` 和开合状态保留，不借复活修复断脉。

来源和正数寿元费用由宿主内容提供。实际扣款为请求与剩余寿元的较小值；即使余额为零也提交活态，用回执标记耗尽，下一次时间推进会寿尽判死。真元、境界、动作以外的既有状态及附属进度均来自原快照，不补发死亡已释放的真元。死亡等待不推进生理时间；复活将结算游标移到可信当前时刻，成功 revision +1。普通网络入口拒绝，活体请求返回 `BODY_ALIVE`。

## 分工与唯一状态

部位、组织和器官各自持有 `hp`，通过 `HealthTarget` 的 `part_id`、`tissue_id` 或 `organ_id` 寻址。皮肤、肌肉、骨骼等是内容包声明的组织类型，各有独立定义与状态。对某组织治疗或扣血，不会自动修改所属部位及邻近组织；需要连带损伤时，由 Addon 明确返回多个目标。

经脉目前使用 `INTACT / LEAKING / SEVERED` 表达结构状态，没有新增经脉 HP。本次 HP 治疗不改变这些状态；断脉恢复、持续伤势与毒性周期另行实施。

| 参与方 | 职责 |
|---|---|
| 宿主 | 确认攻击、命中、治疗或药效事实，校验使用权限，按身体模板装配可信伤害处理器 |
| 伤害策略 | 框架兜底提供随机部位与直接扣血；生物 Addon 替换它，解释伤害类型、减伤、连带变化和是否致死 |
| Framework | 校验请求、目标与剂量，按固定结果改账，清理死亡资源，保存身体、环境释放及回执 |
| 客户端 | 展示权威状态；不能自报治疗量、恢复量或伤害处理结果 |

## 伤害接口

消息定义于 `shared/src/main/proto/kizuna/meridian/v1/health.proto`，Java 类型由 protoc 生成到 `HealthMessages`。流程为：

```text
可信 DamageBody → DamageContext（当前身体 + 伤害）
              → 默认处理器或 Addon 返回 DamageResolution
              → 框架校验并原子提交
```

`DamageBody` 包含来源 `source_id`、正数 `damage_hp`、可省略的命中 `hit`、具体类型 `damage_type` 和致伤机制 `kind = 5`。来源及具体类型为 `namespace:path`；来源用于追溯，不是授权凭证。省略 `hit` 表示交由策略选择；显式提供空目标、未知 ID 或非法分类仍会被拒绝。

可省略的 `death_protection = 6` 由可信宿主提供：`DeathProtection` 包含来源及 1–256 个唯一 HP 账户的正数下限，各下限不能超过账户实际上限。只有伤害策略将本次伤害判为致死时，框架才在同一事务中提高这些账户至指定下限并阻止死亡清账；非致死伤害也会校验完整方案。已经死亡的身体仍拒绝操作。保命物品是否存在、来源是否允许、下限能否满足该生物生存条件，由宿主和生物附属保证，框架不内置图腾或人体阈值。

可省略的 `organ_share = 7` 取值 [0, 1]，表示这一下透进去的份额；框架只校验范围并原样带进伤害上下文，器官层实际分多少由生物 Addon 的伤害策略决定，兜底处理器不读它。

可省略的 `protected_damage_share = 9` 取值 [0, 1]，表示本击受保护的伤害份额；缺省表示旧伤害行为。框架只校验范围并原样带进伤害上下文，具体哪些伤害层应用保护由可信伤害策略决定。

`add_modifiers = 8` 是随这一下一起加上的能力修正（例如被打麻），和扣血在同一笔事务、同一个快照版本里提交：

- 最多 32 条，ID 不能重复；每条的 `source` 必须等于本命令的 `source_id`，`start_millis` 必须留 0，由框架写成这笔事务的身体时钟。
- 身体里已有同 ID、同来源的修正时换成新的，再挨一下是续期，不叠乘；同 ID 但来源不同返回 `ACCESS_DENIED`。
- 引用的组织不存在、加上以后超过身体的修正条数上限，整笔拒绝，血也不扣。
- 这一下致死时不留修正；被保命方案救回来时照常加上。
- 伤害被宿主完全吸收、没有提交 `DamageBody` 时，附带的修正也不会加。

### 致伤机制

`DamageKind` 枚举由 protoc 生成，编号固定；零值和未知编号拒绝。框架兜底对各类使用相同扣血规则，具体差异由生物 Addon 实现。

| 编号 / 枚举 | 含义与例子 |
|---|---|
| 1 / `BLUNT` | 钝击：拳击、碰撞、坠落、挤压 |
| 2 / `CUTTING` | 切割：剑刃、刀刃、割裂 |
| 3 / `PIERCING` | 穿刺：箭、矛、尖刺 |
| 4 / `HEAT` | 灼热：火焰、熔岩、高温 |
| 5 / `COLD` | 寒冷：冰霜、低温 |
| 6 / `ELECTRIC` | 电击：电流、雷电 |
| 7 / `CORROSIVE` | 腐蚀：酸液、接触性腐蚀物 |
| 8 / `TOXIC` | 毒性：已由宿主确认生效的毒性损伤 |
| 9 / `CUSTOM` | 附属自定义机制，具体含义由 `damage_type` 声明 |

五行、材料、武器和术式描述来源，不直接等于致伤机制。例如 `minecraft:fall` 使用 `BLUNT`；火焰主要使用 `HEAT`，火焰冲击也可由宿主拆为灼热与钝击。混合伤害的联合批次尚未定义，不能将多个独立请求声称为一次原子攻击。毒性分类只描述本次 HP 损失，不自动创建持续中毒。

### 通用随机部位兜底

`DefaultBodyDamageHandler` 是未显式装配策略时的默认实现：已有 `hit` 时只扣该账户；没有 `hit` 时，从实际 `part_states` 中 HP 大于零的部位等概率抽取一个。没有候选时返回 `MODULE_UNAVAILABLE`，不伪造部位。它不使用人体 ID、模型体积、护甲或五行分支。剂量小到减不动该账户的血量时，返回空损失，命令照常提交。

默认策略只在投影结果中全部部位 HP 都为零时判死，不含头部、心脏等生物特定阈值。安装的 Addon 完整替换默认策略；它可以复用 `DefaultBodyDamageHandler.selectHit`，也可以自行决定未指定命中的选择规则。其他语言宿主实现相同等概率规则即可，不要求跨语言随机序列一致。

随机数只在新请求计算方案时抽取一次，具体受伤目标保存于 `DamageResolution.losses`。成功重试、存档恢复和 Store 复核沿用固定结果，不重新抽取；提交前失败没有固定命中承诺。Addon 拒绝或返回非法结果时，整次请求失败，不再尝试默认策略。

### 策略接口与固定结果

`DamageResolution.losses` 最多 64 项，每项是唯一目标与正数 HP 损失；空列表可表达免疫。`lethal` 必须显式设置，即使为 false。损失总和不强制等于输入，避免约束附属的减伤、穿透或连带模型。框架逐项验证目标确实存在，过量损失裁剪到零。某个部位归零也不会使框架自行改判死亡。

部位溢出由身体模板策略在 `DamageContext` 的同一快照上预先算成多目标明确剂量，随一次 `DamageResolution` 提交。框架仍不把任何目标扣不完的量自动转移给其他目标。Human 的人体策略按来源系数与接收部位实际上限 HP 分配；护甲由 Vanilla-Damage 在命中处先计算一次，接收部位不再过护甲。

可选字段 `DamageResolution.spillover = 4` 保存这次分配的说明：来源目标 `source`、原始余量 `overflow_hp`、来源系数 `multiplier`、接收剂量 `losses` 和无部位可承受的 `unabsorbed_hp`。接收剂量必须是主 `losses` 的唯一子集，不能回流来源，且接收总量加未承受量等于余量乘系数（允许浮点舍入误差）。该字段只作固定回执，不会再执行一遍；保命恢复、成功重试与调试日志均保留原始事实。没有蔓延的处理器无需提供此字段。

Java 参考装配接口为 `server.BodyDamageHandler.resolve(byte[])`：输入 `DamageContext`，输出 `DamageResolution`。`HealthProtobuf` 提供有界编解码。宿主将实现传入 `BodyCommandHandler` 的完整构造器，且可按模板路由到不同生物 Addon。省略该参数时使用上述默认策略；已装配的路由器仍可对缺少所需生物实现的情况返回 `DAMAGE_HANDLER_UNAVAILABLE`。其他语言使用同一消息与行为契约，无需加载 Java 类。

回调只计算方案，不写身体账本或发送世界副作用。一次新请求只调用一次；成功回执固定原始方案，事务复核不重新调用 Addon。已提交重试与存档重放也不依赖 Addon 当前版本。

## 治疗与主动恢复

`HealBody` 提供来源和 1–256 项唯一目标的 `Healing`。正数剂量恢复目标自身的 HP，止于实际构型的最大值。过量部分无效，不转给其他目标；死体拒绝，不支持复活。均分全身、溢出再分配及普通治疗排除零 HP 部位等规则，由治疗附属计算成明确剂量。

`SetPartHealthLimits` 提供来源及 1–256 个唯一部位的正数新上限。它调整实例实际构型，不修改模板；扩大上限不赠送 HP，降低上限将超额 HP 裁剪到新上限。附属负责记录自己的授予增量并在效果结束时撤销；来源字段不代表框架已实现通用属性叠加系统。

`SetOrganCapacities`（`BodyCommand.set_organ_capacities = 33`）同样走可信健康入口：来源加 1–256 个唯一器官的正数新真元容量，只改这具身体构型里的 `volume_capacity`。新容量低于该器官已占用体积加在途预约时整批以 `CAPACITY_EXCEEDED` 拒绝，真元不会因缩容消失；增量与撤销同样归附属自己记。

`RestoreFatigue` 提供来源和 1–32 项唯一目标的 `FatigueRelief`。目标为组织、声明独立耐力的器官或经脉，按自身单位减少疲劳，最低为零；器官单位为焦耳。体力或精力对应哪个组织，由生物内容定义，不另设平行账户。

主动恢复可以在动作占用期间生效，不停止动作；自然指数恢复仍遵守空闲条件。剂量须为有限正数，浮点舍入导致有效减量无法记录时返回 `NUMERIC_LIMIT`。治疗不会同时恢复疲劳，疲劳恢复不会同时治疗 HP。

## 可信入口与原子性

健康命令使用 `BodyCommandHandler.handleHealthEffect(context, payload)`，仍须经过身份授权、私有策略、身体版本及可信已结算活动时间检查。普通 `handle` 默认返回 `ACCESS_DENIED`，即使普通授权策略放行。宿主不得把可信入口直接注册成玩家可上传剂量的网络通道。

命令字段为 `BodyCommand.damage_body = 23`、`heal_body = 24`、`restore_fatigue = 25`、`confirm_body_death = 26`、`set_part_health_limits = 27`；回执为 `CommandReceipt.health = 11`。`HealthResult` 保存显式死亡标记、释放明细、仅伤害必填的固定处理方案及 `death_prevented = 4`。保命生效时固定原致死方案，但 `died = false`，避免先释放真元再伪造复活。非法目标、重复目标或任一失败均整批回滚；成功只增加一次身体 revision。成功去重键沿用可信调用者、身体和请求 ID。

`ConfirmBodyDeath` 仅携带可信来源 `source_id`，用于宿主已经确认的外部死亡。它不调用伤害策略、不伪造大额伤害，也不将局部 HP 归零；确认死态时保留伤势和疲劳，并按统一死亡规则释放资源。死体的新健康请求返回 `BODY_DEAD`，成功死亡请求的原身份重试仍返回旧回执，不重复释放。该操作没有复活语义。

Addon 判死后，框架清空动作与开脉任务，将内腔、外壁、在途、器官缓存及未完成加工输入各释放一次，保留属性、数量与实际密度，预计产物不提前生成。非致死伤害使开脉所需模块失能时立即中断任务并解除动作占用，保留合法库存和稳定体积。身体、释放账户和回执一起提交。

`InMemoryBodyStore.stage` 按固定方案复算身体与结果，拒绝被改写的候选；已有释放历史恢复时必须一起提供环境余额，不能重放释放。正式持久化实现须提供相同原子性，并与宿主实体死亡等可靠世界输出协调；审计回调只是提交后的尽力通知。

当前来源字段只提供效果追溯。物品扣除、材料费用、通用效果叠加与持续周期尚未合入健康操作；丹药或装备附属接入时仍需相应的可信使用与联合事务。部位上限变更也不等于通用属性修正系统。

## 跨附属健康宿主交换

`health_host.proto` 定义 `HealthHostRequest` / `HealthHostResponse`。Java 参考入口为 `server.BodyHealthHost.exchange(byte[])`，通过 `HealthHostProtobuf` 有界编解码；这是可信宿主与适配附属的装配边界，不可直接暴露为玩家网络通道。

请求包含协议版本 1、关联 ID、宿主身份 `subject_id`，以及三选一操作：`inspect = true`、健康 `RequestEnvelope effect = 11`、或 `RequestEnvelope exertion = 12`。`exertion` 只允许 `body_command.exert_tissues`，单组织 `exert_tissue`、其他身体命令和查询都拒绝；`effect` 仍只允许健康命令。做功不归入 `HealthProtobuf.isHealthCommand`，宿主使用自己的可信上下文转交现有普通 `BodyCommandHandler.handle`，维持普通做功入口可用。

外层和内层请求 ID 必须一致，内部命令仍带实际身体 ID 与预期 revision。宿主绑定身份、检查权限并按可信时刻结算；不能替调用方刷新预期 revision 来绕过并发校验。做功按[整个时段的最低倍率](Technique-Addons.md#已实现的组织能力)检查，能力不足返回原有 `TISSUE_LOAD_EXCEEDED` 等能力失败码；成功及成功重试返回当前快照，重试不重复记疲劳。Framework 已提供格式校验和普通执行路径；Human、Threatening 的 `exertion` 转发由各宿主另行接线。

响应为完整当前 `BodySnapshot`、`unbound = true` 或框架 `RequestFailure`。只有未绑定允许继续寻找其他宿主；拒绝、异常或多个宿主认领时不能切换账本执行。成功效果可附 `health = 13`，内容必须取自同一请求的固定 `HealthResult`；查询不附带，失败和未绑定响应禁止携带。成功重试可返回当前快照，但附带事实仍为原始成功回执。需要根据保命事实消费物品的调用方必须要求该字段，并用原命令核验结果，不能从当前 HP 猜测。其他语言宿主按同一 Protobuf 与行为契约提供入口即可。

读身体另有两个不过字节的方法，调用方优先用它们：`committed(subjectId)` 返回已提交的身体，不推进时间、不建身，身体没变时返回同一个对象，适合阶位、已学功法、身体构型这类不随时间变的读数，派生值由调用方按对象缓存；`inspect(subjectId)` 推进到当前世界时钟后返回身体，首次查询可能建身，适合此刻的真元、HP、疲劳。两者没有协议版本、请求 ID 和外层 oneof：不认领返回空 `Optional`，拒绝抛 `BodyHealthHost.Rejected`（带公开失败码）。默认实现走旧 `exchange`，没覆写的宿主照常可用；`committed` 的默认实现等同 `inspect`。

`BodyCommandHandler` 的七个入口（`handle`、`handleCapturedQi`、`handleHealthEffect`、`handleAddonProgress`、`handleActivity`、`handleModuleTags`、`handleTrainingGrowth`）各有收 `RequestEnvelope`、回 `ResponseEnvelope` 的对象版，进程内宿主用它省掉编解码。对象版照样显式调用 `MeridianProtocol.validateRequest`，校验不过抛异常；分入口检查和字节版完全相同，普通入口收到伤害、治疗、活动、进度命令仍回 `ACCESS_DENIED`。

已认领但暂停的身体返回 `FailureCode.BODY_PAUSED = 47`，不能伪装成 `unbound` 或切回原版生命账本。自动同步调用方应停止该连接或实体的轮询，并只记录一次诊断；身体宿主负责提供恢复方式。Human 玩家宿主通过退出世界后重新加入重新认领同一份身体，保留已有伤势、真元和持久化状态。

## 伤害与临时效果集成

`BodyDamageIntegration.prepare(byte[])` 接收 `DamageIntegrationContext`：真实身份、当前身体、已固定命中的最终伤害以及保命绕过标记。返回 `DamageIntegrationPlan`，必须显式声明是否认领；认领方可减少剂量并提供保命方案，不能增伤或绕过来源禁用。同次伤害最多一方认领，多个认领明确拒绝。此阶段只读，不消费效果余额或物品。

剩余剂量大于零时，由原健康宿主提交身体；完全吸收则不生成零伤害事务。成功后调用 `committed(byte[])`，以 `DamageIntegrationCommit` 提供原上下文、方案、提交后身体和固定保命事实，集成方才扣除本次局部效果余额。通知不是崩溃恢复事务，不承诺外部副作用恰好一次。

两个阶段各有一个收发对象的重载 `prepare(DamageIntegrationContext)` 与 `committed(DamageIntegrationCommit)`，供进程内的伤害接线使用；没有覆写时转到字节方法，旧实现不用改。字节入口每次整份校验；对象入口由调用方用 `DamageIntegrationProtobuf.checkContext / checkPlan / checkCommit` 核对身份、剂量、命中和保命约束，身体的整份结构校验只在宿主提交时做一遍。通知里的提交前后两份身体是引用，消息不可变。

Fabric 发现与原版伤害事件归独立 Vanilla Damage Addon，原版治疗和局部黄心归 Vanilla Healing Addon，Human 提供自己的身体宿主；Framework 不引入 Minecraft 或人体特例。游戏实体与身体账本的跨系统持久化协调仍由宿主负责。
