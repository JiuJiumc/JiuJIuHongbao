# JiuJIuHongbao 2.1.0

基于 wunanc/BSHongbao v2.0.0 的 MIT 分支，包含本插件完整 Java 源码、配置、许可证与 Gradle 工程。
使用 Java 25，在项目目录运行 gradlew.bat -PserverDir="E:/JiuJiu测试服/测试服" clean build 。
将参数替换为实际 26.2 服务端目录，需要 libraries 下的 shiroha-api 26.2.local-SNAPSHOT、Adventure 及相关依赖和 plugins/VaultUnlocked-2.20.3.jar，仅作编译引用。构建包含 32 MiB 堆的分配及并发测试，输出 build/libs/JiuJIuHongbao.jar。

玩家输入 /hongbao open ，选择普通或拼手气，在聊天栏依次输入总金额和份数，cancel 取消。使用原权限 bshongbao.use 和 bshongbao.admin。
正常停服将未领款转入 refunds.txt，重启后发件人上线退回。勿将 refunds.loaded 直接恢复。异常退出无法保证恢复，Vault 结果未知时检查 RECONCILE 日志并人工核账。
