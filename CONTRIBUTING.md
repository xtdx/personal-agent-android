# 参与贡献

## 环境

- JDK 11、Android SDK（platform 33 / build-tools 33）
- Gradle 用仓库自带 wrapper，不需要单独安装

```bash
export JAVA_HOME=/path/to/jdk-11
export ANDROID_HOME=/path/to/android-sdk
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

发布包需要自备签名：复制 `keystore.properties.example` 为 `keystore.properties` 并填入口令，密钥文件不入库。

## 代码约定

- `core/` 不引入 Android API（必要处透传 `Context`），保证 JVM 单测可跑。
- 新增能力优先做成 `Tools` 里的工具，并在 `specs()` 里声明参数与 tier：常用工具 `tier=0` 给全参数，低频工具 `tier=1` 只给名称。
- 任何会改数据或对外发消息的工具，必须加入 `Tools.dangerous` 集合，走 `ConfirmationGate`。
- 新增数据库字段走 `onUpgrade` 的 `ALTER TABLE`，不要直接改 `onCreate` 建表语句了事。
- 提交前跑 `:app:testDebugUnitTest` 与 `:app:assembleDebug`。

## 提交信息

`feat|fix|refactor|docs|chore: 一句话说明`，涉及数据库变更时在正文标注版本号。
