# FlyBook · 航班预订系统

从按城市查票到取消、改签和退款，FlyBook 用一套可在本机运行的服务演示航班预订流程。首页使用公开报价，结果页支持七日票价和航班对比。付款使用模拟通道，访客查票无需账号或外部模型密钥。

[启动与验收](docs/运行与验收.md) · [浏览器回归](web/app/qa-demo/README.md) · [架构与业务规则](docs/架构与业务规则.md)

![FlyBook 首页，展示北京至上海的日期选择、搜索表单和七日低价](docs/home.png)

## 在本机运行

准备 Docker Compose、Python 3.10 以上版本，在仓库根目录执行以下命令。首次启动需要联网下载构建依赖。等待终端显示京沪航班余票和本机地址后再开始演示。

```sh
python flybook.py init
python flybook.py check
python flybook.py start
```

打开 [FlyBook](http://127.0.0.1:3100/)，选择北京到上海、明天出发。切换日期、展开价格趋势，选择两班航班进行对比。

| 日常操作 | 命令 |
| --- | --- |
| 查看服务状态 | `python flybook.py status` |
| 确认京沪余票 | `python flybook.py probe` |
| 停止并保留数据 | `python flybook.py stop` |
| 用本地镜像恢复 | `python flybook.py resume` |

## 从哪里读代码

| 关注点 | 实现 | 对应测试 |
| --- | --- | --- |
| 出发日期与票价趋势 | [FareWeek](web/app/src/components/FareWeek.tsx) · [预订窗口](web/app/src/utils/bookingWindow.ts) | [票价组件](web/app/src/components/__tests__/FareWeek.test.tsx) · [日期边界](web/app/src/utils/__tests__/bookingWindow.test.ts) |
| 航班搜索与报价 | [航班接口](web/app/src/api/flights.ts) · [航班服务](services/api-server/flight-business/src/main/java/com/flight/service/FlightService.java) | [跨接口一致性](web/app/qa-demo/flights.spec.ts) · [预加载与查询缓存](services/api-server/flight-business/src/test/java/com/flight/service/FlightServiceTest.java) |
| 订单金额与退款 | [订单模型](services/api-server/flight-common/src/main/java/com/flight/entity/Order.java) | [金额语义](services/api-server/flight-common/src/test/java/com/flight/entity/OrderAmountSemanticsTest.java) · [退款](services/api-server/flight-business/src/test/java/com/flight/service/OrderServiceRefundTest.java) |
| 候补与库存 | [候补服务](services/api-server/flight-business/src/main/java/com/flight/service/WaitingService.java) | [候补规则](services/api-server/flight-business/src/test/java/com/flight/service/WaitingServiceTest.java) |
| 智能客服 | [知识库](services/ai-server/knowledge) · [时间处理](services/ai-server/app/utils/timeutil.py) | [上海时区测试](services/ai-server/tests/test_timeutil.py) |

## 工程结构

- [web/app](web/app) 使用 React、TypeScript、Vite 和 Ant Design。Vitest 负责单元测试，Playwright 负责本机访客回归。
- [services/api-server](services/api-server) 是基于 Java 17 和 Spring Boot 的多模块后端，使用 MySQL、Redis 和 RabbitMQ。
- [services/api-gateway](services/api-gateway) 通过 Spring Cloud Gateway 转发请求。
- [services/ai-server](services/ai-server) 提供 FastAPI 服务与知识库查询能力。
- [infra/docker-compose](infra/docker-compose) 定义默认 8 个服务和可选的 MinIO 上传服务。仅向本机发布 3100 端口。

## 使用边界

这是本机开发演示，航班、票价、支付与通知使用演示配置。请使用模拟身份资料，勿用于实际出行或公网生产环境。只使用本仓库的新数据卷，切勿复用其他系统的数据库。根目录 `.env` 由启动器生成，不能提交或分享。
