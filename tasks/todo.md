# Todo

## Phase 1: 发布与回归安全
- [x] T1 proguard 保留行号信息
- [x] T2 androidTest 冒烟用例 + 依赖
- [x] T3 pr-checks 仪器化冒烟 job
- [x] T4 public-update monkey 冒烟 + mapping artifact

## Phase 2: 设计 Token
- [x] T5 dimens 扩间距/圆角 token
- [x] T6 布局间距/触控归一
- [x] T7 styles 补 M3 颜色角色别名
- [x] T8 更新弹窗圆角统一（现状 8dp 已符合容器阶梯，保留）

## Phase 3: 无障碍与交互
- [x] T9 触控目标 48dp
- [x] T10 记录动作按钮 contentDescription（核对：适配器已设置，无需改）
- [x] T11 数值 tnum
- [x] T12 MotionUtil 减弱动画
- [x] T13 Manifest 预测式返回

## Phase 4: 验证
- [x] T14 debug+release 构建 & 模拟器实机冒烟
