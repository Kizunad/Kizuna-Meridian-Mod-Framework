# 参与开发：构建与测试

Kizuna 的模组分在几十个仓里，彼此按目录名找对方。维护者用一个内部脚本 kz 来排队、缓存和判定测试结果，**外部贡献者不需要它**，用 Gradle 和下面的脚本就够了。

## 准备

1. 装 JDK 25。Gradle 会自己找到它，系统默认的 `java` 是别的版本也没关系。
2. 建一个空目录，把 Framework 和你要改的仓克隆进去，目录名保持 GitHub 上的仓名：

   ```sh
   mkdir kizuna && cd kizuna
   git clone https://github.com/Kizunad/Kizuna-Meridian-Mod-Framework.git
   git clone https://github.com/Kizunad/<要改的仓>.git
   ```

3. 进到要改的仓，运行：

   ```sh
   python3 ../Kizuna-Meridian-Mod-Framework/scripts/siblings.py
   ```

   它读这个仓和各依赖仓的 Gradle 脚本，把缺的兄弟仓克隆到同一层，再按顺序编出编译时要读的别的仓 JAR。依赖关系以脚本为准，README 里不再逐个列出。加 `--dry-run` 只列出这一层要克隆和要编的，不执行。

## 单测与构建

```sh
./gradlew test     # 单测
./gradlew build    # 单测加打包
```

兄弟仓更新后，在各兄弟仓 `git pull`，再运行一次 `siblings.py`。

## GameTest 与客户端验收

GameTest 和客户端验收会把整套模组装进同一个服务端或客户端，所以要先把装配清单（`scripts/assembly.json`）里所有仓的安装 JAR 编出来：

```sh
python3 ../Kizuna-Meridian-Mod-Framework/scripts/siblings.py --all
```

每个仓的 GameTest 任务名和运行目录参数写在 `assembly.json` 里该仓的 `kz.gametest` 一项。整套要编几十个仓，耗时和内存都不小，外部贡献者可以不跑。

## 提 PR

- 在 PR 里写清楚跑了哪些检查、没跑哪些。
- 没跑的部分，维护者合并前会在完整工作区里补跑。
- 资源由生成脚本产出的仓（比如穿搭、装备模型），改生成脚本并重新生成，不直接手改生成结果。
- bbmodel、json、贴图、短音效照常提交。超过 5MB 的二进制文件（音频原文件、源图、视频）先在 `.gitattributes` 里登记 Git LFS，或者干脆不放进仓；录像、截图、日志不进仓。维护者合并时会拦下超过 5MB 的二进制文件和任何超过 50MB 的文件。
