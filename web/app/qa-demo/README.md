# FlyBook 演示回归

这组用例针对本仓库的 [FlyBook 本机演示](http://127.0.0.1:3100/)。在项目根目录执行启动器的 probe 命令确认有余票后，从 web/app 目录运行以下测试。

## 运行

使用 Node.js 22 或 24。仓库内进入 `web/app`，已有依赖与浏览器时只需最后一条命令。新环境建议在独立副本中安装，避免替换正在使用的 node_modules。

```sh
npm ci --legacy-peer-deps
npx playwright install chromium
npm run test:demo
```

只查接口可执行 `npm run test:demo -- flights.spec.ts`。

## GitHub Actions

[Verify showcase](../../../.github/workflows/verify.yml) 在推送到 main、提交拉取请求或手动触发时执行。独立的 playwright 任务在临时 Ubuntu 环境中启动默认的 8 个服务。后端健康检查依赖本地 FastAPI 服务。访客用例无需外部模型密钥或对象存储。

工作流等待后台生成演示班次，通过站点确认京沪有余票，再运行 11 项 Chromium 页面测试和 5 项接口测试。任务摘要列出通过、失败、跳过和重试后通过的数量。少于 16 项通过或出现失败、跳过、重试后通过，任务都会失败。运行结束后清理本次创建的容器和数据卷。

## 覆盖范围

| 编号 | 场景 | 主要断言 |
| --- | --- | --- |
| H01–H04 | 首页与选城 | 默认航线、日期边界、中文和机场代码、无效输入、同城校验、交换与键盘提交 |
| H05–H06 | 报价与目的地 | 跳转后日期和机场不丢失，报价航班在结果中可见，上海目的地参数正确 |
| S01–S02 | 结果页 | 七日票价、切换日期、详情展开收起、两班航班对比与取消 |
| R390、R820、R03 | 小屏布局 | 390 和 820 像素下选城、筛选及横向溢出，访客登录入口 |
| F01–F05 | 航班接口 | 机场和日期、余票、双向报价、日历与最低价、分页去重、详情一致性 |

## 执行边界

- 只使用公开的查询功能。独立 Playwright 配置不加载旧的登录准备脚本，每项页面测试都使用新上下文。禁用自动重试、录屏、截图和跟踪。
- 使用上海日期。接口用例和结果页从未来三天选取有经济舱余票的京沪航班，本次运行只在内存中复用。示例数据应包含往返报价、多班航班、次日北京至广州航班和可用的七日价格。
- 单进程串行运行，公开接口请求之间有间隔。通常需要一到三分钟。遇到 HTTP 429 先停止并行的访问或压测，等待服务恢复后再运行。接口失败、没有班次或断言不符均会报告失败。
- 访客用例只打开登录表单。真实登录、客服消息、下单、付款、退款以及后台操作不在此套件内。
- 公开展示时使用汇总结果和这里的用例源码。原始报告、浏览器状态、调试跟踪和本机配置留在本地。

## 业务规则复测

在仓库内可另行运行单元测试。以下 Maven 命令从 `services/api-server` 目录启动。已缓存依赖时可以增加 `-o` 使用离线模式。

```sh
mvn -B "-Dtest=OrderAmountSemanticsTest,OrderStatsServiceAmountTest,OrderServiceCancelTest,OrderServiceRefundTest,OrderServiceChangeOrderTest,WaitingServiceTest,FlightServiceTest" -Dsurefire.failIfNoSpecifiedTests=false -Dcheckstyle.skip=true -Dspotbugs.skip=true test
```

这些测试使用业务对象或模拟依赖，分别核对实付与票面金额、消费统计、取消、退款、改签、候补和航班查询。查看 Surefire 报告时需要计入 OrderAmountSemanticsTest 的三个嵌套类。多模块命令允许没有选中用例的模块通过，验收时要确认七个目标类均产生了测试结果。

前端单元测试在 `web/app` 目录执行。

```sh
# 精简版
npm test -- bookingWindow.test.ts FareWeek.test.tsx BookingPanel.test.tsx FlightCard.test.tsx flights.test.ts orderSpending.test.ts
```
