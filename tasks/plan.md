# Implementation Plan: 粤辞 Android 优化项逐项修复

Source: 三份只读侦察结果（release/CI、theme tokens、a11y/interaction）。
Scope: 在现有「公益版」UI 重设计基础上做增量优化，不推翻现有 Bridge 主题与布局结构。

## Overview
在不改变现有信息架构的前提下，逐项修复：(1) 发布与回归安全（R8 映射、仪器化冒烟、CI 与发布前启动校验）；(2) 设计 token 一致性（间距 / 圆角 / M3 颜色角色别名）；(3) 无障碍与交互（触控目标 48dp、内容描述、等宽数字、减弱动画、预测式返回）。所有改动最终由主智能体汇总，构建并实机验证 minified release 不崩溃。

## Architecture Decisions
- 继续使用 Material Components Bridge 主题，仅补充颜色角色别名与 token，不整体切换到 M3 父主题（整体切换需同步替换全部 M2 控件父样式，视觉回归风险大）。
- 发布产物仍保持 2 个资产（APK + SHA256SUMS）的既有校验契约；R8 mapping.txt 作为 CI artifact 保存，不改变 release 资产断言，避免破坏发布流程。
- 触控目标统一提升到 >=48dp；纯装饰图标 contentDescription=@null，可交互图标补齐描述。

## Task List

### Phase 1: 发布与回归安全 (Engineering)
- [ ] Task 1: proguard 保留行号信息（SourceFile/LineNumberTable + renamesourcefileattribute）
- [ ] Task 2: 新增 androidTest 冒烟用例 + runner/rules 依赖
- [ ] Task 3: pr-checks 增加 API35 仪器化冒烟 job
- [ ] Task 4: public-update 增加发布前 monkey 启动冒烟 + 上传 mapping artifact

### Checkpoint: Engineering
- [ ] :app:assembleDebug 通过
- [ ] 冒烟测试源码可编译

### Phase 2: 设计 Token
- [ ] Task 5: 扩充 dimens（间距 scale + 圆角 scale），保留既有别名
- [ ] Task 6: 布局间距/触控目标按 token 归一（activity_main / location picker / result / records）
- [ ] Task 7: styles 补充 M3 颜色角色别名（保留 Bridge 父主题）
- [ ] Task 8: 更新弹窗圆角统一（bg_update_dialog 等）

### Checkpoint: Design
- [ ] :app:assembleDebug 通过
- [ ] 深/浅色模式关键界面视觉正常

### Phase 3: 无障碍与交互
- [ ] Task 9: 触控目标 48dp（44/46/42/36/32 -> >=48）
- [ ] Task 10: 记录条目动作按钮补齐 contentDescription
- [ ] Task 11: 数值文本 tnum 等宽数字
- [ ] Task 12: MotionUtil 支持系统「减弱动画」
- [ ] Task 13: Manifest 启用预测式返回

### Checkpoint: A11y
- [ ] 构建通过；模拟器上启动/查询/弹窗无 FATAL

### Phase 4: 验证
- [ ] Task 14: assembleDebug + assembleRelease（签名）-> 模拟器冷启动、查询、打开地点弹窗、深色模式，logcat 无 FATAL

## Risks and Mitigations
| Risk | Impact | Mitigation |
|------|--------|------------|
| 触控目标放大导致布局溢出 | 中 | 逐布局用 minHeight/fixed 48dp，回归截图检查 |
| MotionUtil 改动引入空指针 | 高 | 用 Context 空安全判断，禁用动画时直接走终态 |
| 发布工作流改动破坏发布 | 高 | 不改 2 资产断言契约；mapping 仅作 artifact |
| 最小化 release 再次崩溃 | 高 | 构建 assembleRelease 并在模拟器实机冒烟 |

## Open Questions
- 是否在验证通过后将本次修复构建为新 GitHub Release 并上传 APK？（发布需用户确认）
