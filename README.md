# JiuJIuHongbao 2.1.8

拼手气红包全部到账后公布一位手气王，同额按成功结算顺序。存在待核账领取时不评选。

玩家红包最低总额默认 10 J点。仅控制台执行 hb system <在线玩家名>，定向赠送一份 10 J点系统红包，点击才入账，过期作废。

基于 wunanc/BSHongbao v2.0.0 的 MIT 分支，包含本插件完整 Java 源码、配置、许可证与 Gradle 工程。
使用 Java 25，在项目目录运行 gradlew.bat -PserverDir="E:/JiuJiu测试服/测试服" clean build 。
将参数替换为实际 26.2 服务端目录，需要 libraries 下的 shiroha-api 26.2.local-SNAPSHOT、Adventure 及相关依赖和 plugins/VaultUnlocked-2.20.3.jar 和 plugins/PlugManX-3.2.1.jar，仅作编译引用。构建包含 32 MiB 堆的分配及并发测试，输出 build/libs/JiuJIuHongbao.jar。

玩家输入 /hb 或 /hb open（原 /hongbao 仍可用） ，选择普通或拼手气，在聊天栏依次输入总金额和份数，cancel 取消。使用原权限 bshongbao.use 和 bshongbao.admin。
使用服务端 SQLite 驱动。构建检查另需 libraries 中的 sqlite-jdbc 3.53.2.0 和 slf4j-api 2.0.18。
账本 ledger.db 保存未领余额和结算前预留，重启后未领余额退给发件人。自动导入一次旧 refunds.txt。旧 refunds.loaded 请人工核验，勿直接回放。
控制台 hb review [页码] 每页显示 10 条待核账交易，默认第一页，处理记录后重新查询。退款按轮次依次尝试，明确失败的记录排到队尾，金额单位为J点。查经济流水确认后用 hb review <交易ID> applied 或 failed 分别表示原操作已生效或未生效。

物品红包：打开 /hb 后选择“物品红包”，输入份数即可把主手整组物品平均拆分发出。领取时在玩家实体线程内放入背包，背包空间不足会回滚本次领取；过期、正常停服或重载时未领取物品进入 item-refunds.yml，发件人上线且背包有空间后自动退回。相关按钮、消息和开关位于 config.yml 的 items.item-packet、redpacket.item-packets 和 messages.*.item-*。
