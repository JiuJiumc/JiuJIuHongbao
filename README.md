# JiuJIuHongbao 2.1.12

拼手气红包全部到账后公布一位手气王，同额按成功结算顺序。存在待核账领取时不评选。

玩家红包最低总额默认 10 J点。仅控制台执行 hb system <在线玩家名>，定向赠送一份 10 J点系统红包，点击才入账，过期作废。

基于 wunanc/BSHongbao v2.0.0 的 MIT 分支，包含本插件完整 Java 源码、配置、许可证与 Gradle 工程。
使用 Java 25，在项目目录运行 gradlew.bat -PserverDir="E:/JiuJiu测试服/测试服" clean build 。
将参数替换为实际 26.2 服务端目录，需要 libraries 下的 shiroha-api 26.2-SNAPSHOT、Adventure 5.2.0 及相关依赖和 plugins/VaultUnlocked-2.20.3.jar 和 plugins/PlugManX-3.2.1.jar，仅作编译引用。构建包含 32 MiB 堆的分配及并发测试，输出 build/libs/JiuJIuHongbao.jar。

玩家输入 /hb 或 /hb open（原 /hongbao 仍可用） ，选择普通或拼手气，在聊天栏依次输入总金额和份数，cancel 取消。使用原权限 bshongbao.use 和 bshongbao.admin。
使用服务端 SQLite 驱动。构建检查另需 libraries 中的 sqlite-jdbc 3.49.1.0、slf4j-api 2.0.18、SnakeYAML 2.6 和 Kyori option 1.1.0。
账本 ledger.db 保存未领余额和结算前预留，重启后未领余额退给发件人。自动导入一次旧 refunds.txt。旧 refunds.loaded 请人工核验，勿直接回放。
控制台 hb review [页码] 每页显示 10 条待核账交易，默认第一页，处理记录后重新查询。退款按轮次依次尝试，明确失败的记录排到队尾，金额单位为J点。查经济流水确认后用 hb review <交易ID> applied 或 failed 分别表示原操作已生效或未生效。

## 主手物品红包

主手拿好整组物品，输入 /hb，左键点物品红包，聊天输入份数。每人限领一份，发件人不能自领。份数不能超过物品数和配置上限，每份至少一个，余数依次分给前几份。切换栏位、修改数量或物品属性会取消发送。满背包放不下整份时，本次不领取，可腾出空间再试。最后一份正在结算时提示稍后重试。主手从点击按钮时开始核对，菜单按打开时的配置显示并响应。

配置沿用 config.yml 的 items.item-packet、redpacket.item-packets.enabled、messages 下的物品提示。老配置没有 item-packets 节时缺省启用。enabled 接受 true 和 false（也兼容带引号的写法），值无效时关闭发送并记录警告。默认槽位 13，旧配置已占用则优先 12、14。/hb reload 仅重读配置并清理输入会话，已发红包不退款。过期或重启后剩余物品自动退回，玩家离线或背包放不下时等待上线或约 30 秒后重试。禁用发送不影响已有红包领取和退款。

升级前先等旧版红包结清，正常停服。保留 ledger.db 和旧 item-refunds.yml，后者在首次检测到时整批导入一次，原件不再更新。不要单独回放旧文件或用旧版重复读取。需要降级时请先确认没有活动红包、待退款或待核账记录，并将已导入的旧文件隔离，保留完整数据快照。

背包存档与 SQLite 无法一起原子提交。异常断电后请比对玩家存档及日志，核实 hb review 中的交易再处理，勿盲目重发。发包 applied 表示已扣货，核账后退给发件人。领取或退款 applied 表示已到账，不再补发。failed 表示操作未发生，未送达的份额退给发件人。若仅部分写入，先人工核对并补齐差额。

## 2.1.12 账本与内存

物品退款和待核账队列仅保留摘要，完整物品仍由 ledger.db 保存。在账本工作线程按单读取，提交前复核数量、归属和物品。重试只接受当次回调。重复的未结清发包、收件人异常及重复结算由账本拒绝。保留既有库表，首次打开自动增加物品流水索引。活动物品红包在领取完或到期前仍会保存一份物品快照。
