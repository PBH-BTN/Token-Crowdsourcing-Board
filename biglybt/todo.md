# BiglyBT 互操作计划

对应 [PBH-BTN/Token-Crowdsourcing-Board#2](https://github.com/PBH-BTN/Token-Crowdsourcing-Board/issues/2)。本目录是交付物工作区。本次开发使用的六个参考仓库位于 `../../upstream/`，保留独立 Git 历史。首次构建可以自动获取所需源码，详见[构建说明](java/README.md)。

## 执行顺序

- [x] 准备工作。分别克隆 BiglyBT、BiglyBT-plugin-mlDHT、BiglyBT-plugin-azutp、BiglyBT-plugin-azrating、BiglyBT-plugin-azmsgsync、BiglyBT-plugin-aznettorbrowser，记录本次对应的提交版本。
- [x] 并行查阅源码，追踪分布式数据库、社区聊天室、种子评级、标签交换与共享、种子评论的入口、存储、键值格式、通信、时序和边界。区分各网络及插件的责任。
- [x] 在 [Markdown](docs/principles.md) 中整理原理及可定位的源码依据。在 reStructuredText 中按 BEP 草案格式描述互操作所需的字节、字段、消息流程、版本约束与示例。
- [x] 设计四种 SDK 的[共同能力与错误语义](api.md)，明确二进制数据、超时、异步结果、生命周期及运行依赖。优先复用上游协议栈，保证与现有网络的兼容性。
- [x] 并行实现 [Java](java/)、[Go](go/)、[Rust](rust/)、[C++](cpp/) SDK，为每种语言提供可运行用例、构建说明和针对性测试。
- [x] 在隔离环境做[跨语言写入、读取和事件互联](interop/)，覆盖五项功能与必要失败路径，区分本地测试和[双节点协议验证](localnet/)。
- [x] 通过独立配置目录以只读方式连接现有 BiglyBT 网络，记录[成功判据、结果、日期和局限](README.md#验证记录)。公共网络上不发布测试内容。
- [x] 汇总[安装与使用方式、测试命令和结果](README.md)，检查提交范围，提交到独立分支并向原仓库发起 PR。

## 分工与验收

主任务负责计划、资源准备、接口协调、验收和提交。并行子任务负责上游调查、协议文档、SDK 编码和测试。验收时分别标出编译、隔离环境互联、上游实现互操作和现网可达性，避免用某一项替代其他项目的结果。

## 上游快照

| BiglySoftware 仓库 | 本次克隆的提交 |
| --- | --- |
| BiglyBT | [cf85610f8b902c3ee65fb49493ea0b72140353ec](https://github.com/BiglySoftware/BiglyBT/commit/cf85610f8b902c3ee65fb49493ea0b72140353ec) |
| BiglyBT-plugin-mlDHT | [6fca58501e3af72ed5d3265d5aaa7b81f7695900](https://github.com/BiglySoftware/BiglyBT-plugin-mlDHT/commit/6fca58501e3af72ed5d3265d5aaa7b81f7695900) |
| BiglyBT-plugin-azutp | [02085b628b1d95aaccb320f9f59e6c3855cb4400](https://github.com/BiglySoftware/BiglyBT-plugin-azutp/commit/02085b628b1d95aaccb320f9f59e6c3855cb4400) |
| BiglyBT-plugin-azrating | [85232e7a64749a11c49acc58a85445d120a609bc](https://github.com/BiglySoftware/BiglyBT-plugin-azrating/commit/85232e7a64749a11c49acc58a85445d120a609bc) |
| BiglyBT-plugin-azmsgsync | [16237e5b87fcee2408434d8b7f61b9b2ff29bae9](https://github.com/BiglySoftware/BiglyBT-plugin-azmsgsync/commit/16237e5b87fcee2408434d8b7f61b9b2ff29bae9) |
| BiglyBT-plugin-aznettorbrowser | [1ca06296c6cf27fdaa181d7d282a4302d040e990](https://github.com/BiglySoftware/BiglyBT-plugin-aznettorbrowser/commit/1ca06296c6cf27fdaa181d7d282a4302d040e990) |
