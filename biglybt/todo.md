# BiglyBT 互操作计划

对应 [PBH-BTN/Token-Crowdsourcing-Board#2](https://github.com/PBH-BTN/Token-Crowdsourcing-Board/issues/2)。本目录是交付物工作区。参考仓库存放在工作区外的同级 `../../upstream/`，保留独立 Git 历史。

## 执行顺序

- [ ] 准备工作。分别克隆 BiglyBT、BiglyBT-plugin-mlDHT、BiglyBT-plugin-azutp、BiglyBT-plugin-azrating、BiglyBT-plugin-azmsgsync、BiglyBT-plugin-aznettorbrowser，记录本次对应的提交版本。
- [ ] 并行查阅源码，追踪分布式数据库、社区聊天室、种子评级、标签交换与共享、种子评论的入口、存储、键值格式、通信、时序和边界。区分各网络及插件的责任。
- [ ] 在 Markdown 中整理原理及可定位的源码依据。在 reStructuredText 中按 BEP 草案格式描述互操作所需的字节、字段、消息流程、版本约束与示例。
- [ ] 设计四种 SDK 的共同能力与错误语义，明确二进制数据、超时、异步结果、生命周期及运行依赖。优先复用上游协议栈，保证与现有网络的兼容性。
- [ ] 并行实现 Java、Go、Rust、C++ SDK，为每种语言提供可运行用例、构建说明和针对性测试。
- [ ] 在隔离环境做跨语言写入、读取和事件互联，覆盖五项功能与必要失败路径，区分本地测试和真实协议验证。
- [ ] 通过独立配置目录以只读方式连接现有 BiglyBT 网络，记录可复查的成功判据、结果、日期和局限。公共网络上不发布测试内容。
- [ ] 汇总安装与使用方式、测试命令和结果，检查提交范围，提交到独立分支并向原仓库发起 PR。

## 分工与验收

主任务负责计划、资源准备、接口协调、验收和提交。并行子任务负责上游调查、协议文档、SDK 编码和测试。验收时分别标出编译、隔离环境互联、上游实现互操作和现网可达性，避免用某一项替代其他项目的结果。
