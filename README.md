# 列车PRO排位（ranked play）显示系统 - 服务端

Fabric 1.21.1 服务端模组，负责对局结算、段位计算与管理、JSON 持久化及 S2C 段位推送。

# 不是残月列车官方仓库！！！也不是官方开发！！！这个仓库不是由残月团队开发
#  不是残月列车官方仓库！！！也不是官方开发！！！这个仓库不是由残月团队开发
#   不是残月列车官方仓库！！！也不是官方开发！！！这个仓库不是由残月团队开发
#  不是残月列车官方仓库！！！也不是官方开发！！！这个仓库不是由残月团队开发
# 不是残月列车官方仓库！！！也不是官方开发！！！这个仓库不是由残月团队开发

## 功能

- 对局结束自动结算（胜负加减分、段位升降、保级保护）
- 段位数据 JSON 持久化（`config/habirank/ranks.json`）
- 管理员指令：`/habirank me`、`/habirank top`、`/habirank reload`
- S2C 网络推送段位变化到客户端（客户端可选安装）
- 所有排位算分逻辑在服务端完成，客户端零算分

## 构建

```bash
./gradlew :server:build
```

构建产物：`server/build/libs/habirank-server-0.1.0.jar`

> **注意**：编译需要 SRE 4.3.5 主模组 jar 放置于 `server/libs/starrailexpress-4.3.5.jar`。
> 该 jar 受版权保护，不包含在本仓库中，请从 SRE 官方渠道获取。

## 依赖

- Minecraft 1.21.1
- Fabric Loader >= 0.16.0
- Fabric API
- Java 21+
- StarRailExpress 4.3.5（编译期依赖）

## 安装

将构建好的 jar 文件放入服务端 `mods/` 目录。

## 相关仓库

- 客户端模组：StarRailExpress-rankedplay-client
- 

## License

GPL-3.0
