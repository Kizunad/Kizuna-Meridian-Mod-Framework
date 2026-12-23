# 组织训练成长

组织训练是 Framework 的通用状态能力。生物或功法附属在组织定义中声明 `TissueTraining`，
可信活动再用 `ActivityEffort.training = true` 记录做功，宿主也可以把真实动作的多组织做功
（`ExertTissues.training = true`）交给 `handleExertion`；框架不按组织名称猜测哪些组织可以训练。

## 参数与状态

| 字段 | 单位 | 含义 |
|---|---|---|
| `maximum_growth` | 无量纲 | 耐力成长上限，例如 `0.5` 表示最多增加 50% |
| `consolidation_half_life_seconds` | 模拟秒 | 组织空闲时待巩固负荷减半所需时间 |
| `work_joules_per_growth` | 焦耳 | 完整成长 1.0 所需的巩固做功 |
| `burst_maximum_growth` | 无量纲 | 可缺省，缺省 0。爆发功率成长上限，与耐力共用同一成长值 |
| `exhaustion_fatigue_ratio` | 0–1 | 可缺省，缺省 1。疲劳达到容量的这个比例后，做功算接近力竭 |
| `exhaustion_load_multiplier` | 倍 | 可缺省，缺省 1。接近力竭那部分做功记入待巩固负荷的倍率，正数 |
| `youth_age_limit_seconds` | 生物秒 | 可缺省，缺省 0。身体年龄低于此值时为年少期 |
| `youth_load_multiplier` | 倍 | 可缺省，缺省 1。年少期训练负荷倍率，正数，与力竭倍率相乘 |
| `training_growth` | 无量纲 | 已巩固成长，保存于身体状态 |
| `pending_training_load` | 焦耳 | 尚未巩固的实际做功，保存于身体状态 |

五个可缺省字段都不写时，行为与只有前三项的旧定义完全一样：做功按实际焦耳记负荷，只长耐力。

训练做功同时按普通组织做功规则增加疲劳。能力查询把有效耐力乘以 `1 + training_growth`，
把爆发功率乘以 `1 + training_growth × burst_maximum_growth / maximum_growth`：两项随同一成长值同比例
走向各自上限。力量保持定义值。

## 负荷加权

一笔训练做功 `W` 记入待巩固负荷时，先按做功开始时的疲劳 `f`、疲劳容量 `C`、本次可用有效耐力 `E`
拆出接近力竭的部分。一次做功内疲劳随做功线性上升，所以到达阈值 `T = exhaustion_fatigue_ratio × C`
需要的做功是 `(T - f) / (C - f) × E`：

```text
exhausted = W                                  （f ≥ T）
exhausted = max(0, W - (T - f) / (C - f) × E)  （f < T）
load = ((W - exhausted) + exhausted × exhaustion_load_multiplier)
       × youth（年龄 < youth_age_limit_seconds 时取 youth_load_multiplier，否则 1）
```

年龄取做功发生时身体的生物年龄。年少和力竭两个倍率相乘：年少又练到力竭最快。

## 更换训练参数

身体保存出生时的构型，内容改了训练参数也不会自动改到已有身体上。可信宿主读档时比对实际定义和当前配置，
不一致就提交 `SetTissueTraining`（见[宿主接入](Host-Integration.md)）整块替换；新耐力上限低于已巩固成长时，
成长截到新上限，待巩固负荷保留。

## 巩固时序

`ACTIVE` 模式下，组织没有被任何 `BodyAction` 占用、组织和所属部位仍有 HP 时，经过 `t` 秒后：

```text
remaining = pending × 2^(-t / consolidation_half_life_seconds)
consolidated = pending - remaining
growth += consolidated / work_joules_per_growth
          × (maximum_growth - growth) / maximum_growth
```

成长按上限裁剪；达到上限时清除剩余待巩固负荷。动作占用期间、`LIFESPAN_ONLY` 冻结期间和失能期间
不巩固，之后从保存的负荷继续。没有训练定义的组织必须保持成长和负荷为零。

训练字段是快照与模板 Protobuf 的兼容新增，身体 schema 仍为 3；旧组织解码为零状态。
可信活动的训练标记和 `advance_time` 的巩固在同一身体事务内提交，失败不会发布部分疲劳或成长。

[组织耐力与精力恢复](Tissue-Recovery.md)说明疲劳恢复和动作占用，[基础数据定义](Data-Definitions.md)说明
组织定义与身体状态的所有权。
