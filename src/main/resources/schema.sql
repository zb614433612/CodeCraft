-- 创建会话表
CREATE TABLE IF NOT EXISTS conversation (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(255) NOT NULL COMMENT '会话名称',
  user_id BIGINT COMMENT '用户ID，关联sys_user.id',
  agent_type VARCHAR(50) DEFAULT 'code_assistant' COMMENT '会话类型：code_assistant',
  agent_config_id BIGINT COMMENT '所属Agent配置ID，关联agent_config.id',
  work_dir VARCHAR(500) COMMENT '会话级工作目录',
  created_at DATETIME NOT NULL COMMENT '创建时间',
  updated_at DATETIME NOT NULL COMMENT '更新时间'
);

-- 创建会话消息表
CREATE TABLE IF NOT EXISTS conversation_message (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  conversation_id BIGINT NOT NULL COMMENT '会话ID',
  role VARCHAR(20) NOT NULL COMMENT '消息角色: system, user, assistant, tool',
  content LONGTEXT COMMENT '消息内容',
  reasoning LONGTEXT COMMENT '思考过程（仅assistant角色）',
  tool_calls LONGTEXT COMMENT '工具调用数据块（JSON格式）',
  turn_id VARCHAR(50) COMMENT '前端生成的turnId，用于匹配回滚快照',
  message_type VARCHAR(32) DEFAULT NULL COMMENT '消息类型：NULL=普通消息，desktop_inject=桌面截图自动注入（前端不渲染为用户气泡）',
  latest_reminder LONGTEXT COMMENT 'DeepSeek latest_reminder 内容（每轮用户消息一条）',
  tool_status VARCHAR(16) DEFAULT NULL COMMENT '工具结果结构化状态：success/error/cancelled；NULL=历史数据（前端按文本兜底推断）',
  tool_error_code VARCHAR(64) DEFAULT NULL COMMENT '工具结果结构化错误码（INVALID_ARGS/NOT_FOUND/TIMEOUT/BUSINESS_ERROR/INTERNAL 等）；NULL=非失败或历史数据',
  created_at DATETIME NOT NULL COMMENT '创建时间',
  FOREIGN KEY (conversation_id) REFERENCES conversation(id) ON DELETE CASCADE
);

-- 创建上下文压缩记录表
CREATE TABLE IF NOT EXISTS conversation_compaction (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  conversation_id BIGINT NOT NULL COMMENT '所属会话ID',
  summary LONGTEXT NOT NULL COMMENT '压缩后的结构化摘要内容（Markdown格式）',
  start_message_id BIGINT NOT NULL COMMENT '被压缩的起始消息ID',
  end_message_id BIGINT NOT NULL COMMENT '被压缩的结束消息ID',
  token_savings INT NOT NULL DEFAULT 0 COMMENT '压缩节省的token数',
  superseded BOOLEAN NOT NULL DEFAULT 0 COMMENT '是否已被后续压缩覆盖（逻辑删除）',
  created_at DATETIME NOT NULL COMMENT '创建时间',
  FOREIGN KEY (conversation_id) REFERENCES conversation(id) ON DELETE CASCADE
);

-- 创建用户表（使用sys_user避免关键字冲突）
CREATE TABLE IF NOT EXISTS sys_user (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  username VARCHAR(50) NOT NULL UNIQUE COMMENT '用户名',
  password VARCHAR(32) NOT NULL COMMENT '密码（MD5加密，32位）',
  nickname VARCHAR(50) COMMENT '用户昵称',
  role VARCHAR(20) DEFAULT 'user' COMMENT '角色：admin=管理员, user=普通用户',
  email VARCHAR(100) COMMENT '邮箱',
  phone VARCHAR(20) COMMENT '手机号',
  avatar VARCHAR(255) COMMENT '头像URL',
  status TINYINT DEFAULT 1 COMMENT '状态：1=启用, 0=禁用',
  create_time DATETIME NOT NULL COMMENT '创建时间',
  update_time DATETIME NOT NULL COMMENT '更新时间'
);



-- ============================================================
-- Skill 技能系统
-- ============================================================
CREATE TABLE IF NOT EXISTS skill (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(100) NOT NULL COMMENT '技能名称',
  description VARCHAR(1024) NOT NULL COMMENT '技能描述（与 Agent Skills 标准上限 1024 一致）',
  tool_names TEXT NOT NULL COMMENT '工具名称列表，JSON数组格式',
  instructions TEXT COMMENT '技能指令/提示词',
  trigger_words TEXT COMMENT '触发词/同义词，JSON数组。如 ["查天气","气温","天气","温度","预报"]',
  confidence DOUBLE DEFAULT 0.5 COMMENT '置信度 0.0-1.0',
  usage_count INT DEFAULT 0 COMMENT '使用次数',
  success_count INT DEFAULT 0 COMMENT '成功次数',
  fail_count INT DEFAULT 0 COMMENT '失败次数',
  user_id BIGINT NOT NULL COMMENT '所属用户ID',
  agent_type VARCHAR(50) NOT NULL COMMENT '所属助手类型 code_assistant',
  agent_config_id BIGINT COMMENT '所属Agent配置ID（null=全局技能）',
  license VARCHAR(100) COMMENT '许可证名称或 LICENSE 文件名（Agent Skills 标准字段）',
  compatibility VARCHAR(500) COMMENT '环境要求：所需系统包/网络/目标产品（标准字段，≤500 字符）',
  metadata TEXT COMMENT '附加元数据，JSON 对象字符串（标准字段，任意 string→string 键值）',
  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
  updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- H2 兼容的索引创建（MySQL 的 INDEX 内联定义在 H2 的 MODE=MySQL 下部分不支持）
CREATE INDEX IF NOT EXISTS idx_skill_user_agent ON skill(user_id, agent_type);
CREATE INDEX IF NOT EXISTS idx_skill_agent_config_id ON skill(agent_config_id);
CREATE INDEX IF NOT EXISTS idx_skill_confidence ON skill(confidence);


-- ============================================================
-- 多Agent协作：子Agent执行记录表
-- ============================================================
CREATE TABLE IF NOT EXISTS sub_agent_log (
  id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键',
  agent_id VARCHAR(100) NOT NULL COMMENT '子Agent唯一标识，如 sub-dal-1（由主Agent指定）',
  parent_conversation_id BIGINT NOT NULL COMMENT '父会话ID，关联 conversation.id',
  parent_turn_id VARCHAR(50) COMMENT '创建该子Agent的那条消息的 turnId，用于消息级联删除',
  name VARCHAR(200) COMMENT '子Agent名称',
  status VARCHAR(20) NOT NULL DEFAULT 'running' COMMENT '状态：running / completed / failed / timeout',
  instructions TEXT COMMENT '子Agent的完整任务描述（由主Agent传入）',
  context_mode VARCHAR(20) DEFAULT 'inherit_summary' COMMENT '上下文继承模式：inherit_summary / inherit_full / none',
  tools TEXT COMMENT '子Agent可用的工具列表，JSON数组格式',
  skills TEXT COMMENT '子Agent可用的技能列表，JSON数组（名称或ID）',
  summary TEXT COMMENT '结构化执行摘要（返回给主Agent的文本）',
  full_messages LONGTEXT COMMENT '子Agent的完整消息历史（JSON格式，含system/user/assistant/tool全部消息）',
  file_changes TEXT COMMENT '文件变更记录，JSON格式：{"created":[],"modified":[],"deleted":[]}',
  compile_result VARCHAR(50) COMMENT '编译结果：passed / failed / not_run',
  iterations_used INT DEFAULT 0 COMMENT '实际使用的迭代次数',
  max_iterations INT DEFAULT 30 COMMENT '最大允许迭代次数',
  error_message TEXT COMMENT '错误信息（状态为failed/timeout时记录）',
  created_at DATETIME NOT NULL COMMENT '创建时间',
  completed_at DATETIME COMMENT '完成时间',
  updated_at DATETIME NOT NULL COMMENT '更新时间',
  FOREIGN KEY (parent_conversation_id) REFERENCES conversation(id) ON DELETE CASCADE
);


-- ============================================================
-- 角色菜单权限管理模块
-- ============================================================

-- 1. 菜单表（menu_type: LINK=对话组, AI=AI能力组, TOOL=数据与工具组, SYSTEM=系统组, MANAGE=管理页面/底部菜单）
CREATE TABLE IF NOT EXISTS sys_menu (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(50) NOT NULL COMMENT '菜单名称',
  path VARCHAR(200) COMMENT '前端路由路径',
  icon VARCHAR(50) COMMENT '图标名称（如 RobotOutlined）',
  parent_id BIGINT DEFAULT NULL COMMENT '父菜单ID',
  sort_order INT DEFAULT 0 COMMENT '排序号',
  permission_code VARCHAR(100) COMMENT '权限标识',
  menu_type VARCHAR(20) DEFAULT 'LINK' COMMENT '类型：LINK=对话, AI=AI能力, TOOL=数据与工具, SYSTEM=系统, MANAGE=管理页面',
  visible BOOLEAN DEFAULT 1 COMMENT '是否可见',
  status TINYINT DEFAULT 1 COMMENT '状态：1=启用, 0=禁用',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP
);

-- 2. 角色表
CREATE TABLE IF NOT EXISTS sys_role (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(50) NOT NULL COMMENT '角色名称',
  code VARCHAR(50) NOT NULL UNIQUE COMMENT '角色编码',
  description VARCHAR(200) COMMENT '角色描述',
  status TINYINT DEFAULT 1 COMMENT '状态：1=启用, 0=禁用',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP
);

-- 3. 角色-菜单关联表
CREATE TABLE IF NOT EXISTS sys_role_menu (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  role_id BIGINT NOT NULL COMMENT '角色ID',
  menu_id BIGINT NOT NULL COMMENT '菜单ID',
  CONSTRAINT uk_role_menu UNIQUE (role_id, menu_id),
  FOREIGN KEY (role_id) REFERENCES sys_role(id) ON DELETE CASCADE,
  FOREIGN KEY (menu_id) REFERENCES sys_menu(id) ON DELETE CASCADE
);

-- 初始化数据
-- 角色
INSERT INTO sys_role (id, name, code, description) VALUES (1, '管理员', 'admin', '系统管理员，拥有所有权限');
INSERT INTO sys_role (id, name, code, description) VALUES (2, '普通用户', 'user', '普通用户，仅基础功能');

-- 菜单项（LINK=对话组, AI=AI能力组, TOOL=数据与工具组, SYSTEM=系统组, MANAGE=管理页面/底部菜单入口）
INSERT INTO sys_menu (id, name, path, icon, parent_id, sort_order, menu_type) VALUES
(4, 'AI 助手', '/code-assistant', 'CodeOutlined', NULL, 4, 'LINK'),
(5, '用户管理', '/user-management', 'UserOutlined', NULL, 5, 'MANAGE'),
(6, '菜单权限管理', '/menu-permission', 'SafetyOutlined', NULL, 6, 'MANAGE'),
(7, '个人信息', '/profile', 'FormOutlined', NULL, 7, 'MANAGE'),
(8, '配置', '/config', 'SettingOutlined', NULL, 2, 'SETTING');

-- 管理员分配所有菜单
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r, sys_menu m WHERE r.code = 'admin';

-- 普通用户分配左侧菜单 + 个人信息
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r, sys_menu m
WHERE r.code = 'user' AND m.name IN ('AI 助手','个人信息');

-- ============================================================
-- 系统配置表（用户动态配置，如 DeepSeek API Key）
-- ============================================================
CREATE TABLE IF NOT EXISTS sys_config (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  config_key VARCHAR(100) NOT NULL UNIQUE COMMENT '配置键',
  config_value TEXT COMMENT '配置值',
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP
);

-- 引导状态（onboarding.status / onboarding.completed-at）**由运行时写入**（OnboardingServiceImpl 的 getStatus / complete）：
--   · onboarding.status      ：键不存在 = 未写入；notCompleted；completed
--   · onboarding.completed-at：完成时间（ISO 字符串，审计用）
-- ⚠️ 禁止在此处 INSERT 这两个键的初始行 —— 那会把「未写入」坡缩成 notCompleted，把老库用户拉回引导页。
INSERT INTO sys_config (config_key, config_value) VALUES ('deepseek_api_key', '');

-- ============================================================
-- 定时任务表
-- ============================================================
CREATE TABLE IF NOT EXISTS schedule_task (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(100) NOT NULL COMMENT '任务名称',
  agent_type VARCHAR(50) NOT NULL COMMENT 'Agent类型',
  agent_config_id BIGINT COMMENT 'Agent配置ID，关联agent_config.id',
  instruction TEXT NOT NULL COMMENT '任务指令',
  cron_expression VARCHAR(100) COMMENT 'cron表达式（周期任务）',
  execute_time DATETIME COMMENT '指定执行时间（一次性任务）',
  status VARCHAR(20) DEFAULT 'ENABLED' COMMENT '状态：ENABLED/DISABLED',
  last_execute_time DATETIME COMMENT '上次执行时间',
  last_conversation_id BIGINT COMMENT '上次执行的会话ID',
  execute_count INT DEFAULT 0 COMMENT '已执行次数',
  max_execute_count INT DEFAULT 0 COMMENT '最大执行次数（0=不限）',
  reuse_conversation BOOLEAN DEFAULT FALSE COMMENT '周期任务是否复用上次会话',
  permission_level VARCHAR(20) DEFAULT 'workspace' COMMENT '权限档位：read / workspace / full',
  max_iterations INT DEFAULT 100 COMMENT '工具循环轮次预算',
  user_id BIGINT NOT NULL COMMENT '创建者用户ID',
  created_at DATETIME DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME DEFAULT CURRENT_TIMESTAMP
);

-- 新增 SETTING 菜单：定时任务
INSERT INTO sys_menu (id, name, path, icon, parent_id, sort_order, menu_type) VALUES
(9, '定时任务', '/schedule-tasks', 'ClockCircleOutlined', NULL, 6, 'SETTING');

-- 新增 SETTING 菜单：运行日志
INSERT INTO sys_menu (id, name, path, icon, parent_id, sort_order, menu_type) VALUES
(10, '运行日志', '/logs', 'FileTextOutlined', NULL, 7, 'SETTING');

-- 管理员分配新菜单
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r, sys_menu m WHERE r.code = 'admin' AND m.id IN (9, 10);

-- ============================================================
-- 自定义 Agent 配置表
-- ============================================================
CREATE TABLE IF NOT EXISTS agent_config (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(100) NOT NULL COMMENT 'Agent 名称',
  description VARCHAR(500) COMMENT 'Agent 描述',
  avatar VARCHAR(255) DEFAULT '🤖' COMMENT '头像（本地 /api/avatar/file/... URL 或默认 emoji，如 🤖）',
  system_prompt TEXT COMMENT '系统提示词（为空则使用默认 code_agent_prompt.txt）',
  tool_names TEXT COMMENT '可用工具列表，JSON数组，null=全部工具',
  model_name VARCHAR(100) DEFAULT 'deepseek-v4-flash' COMMENT '模型名称',
  thinking_mode VARCHAR(20) DEFAULT 'non-thinking' COMMENT '思考模式：non-thinking/thinking/thinking_max',
  execution_mode VARCHAR(10) DEFAULT 'manual' COMMENT '执行模式：auto/manual',
  temperature DOUBLE DEFAULT 0.3 COMMENT '采样温度，0-2之间，控制输出随机性',
  work_dir VARCHAR(500) COMMENT '工作目录（绝对路径），为空使用项目根目录',
  sort_order INT DEFAULT 0 COMMENT '排序号',
  enabled BOOLEAN DEFAULT 1 COMMENT '是否启用',
  is_default BOOLEAN DEFAULT 0 COMMENT '是否为默认Agent',
  is_builtin BOOLEAN DEFAULT 0 COMMENT '是否为内置Agent（不允许修改删除）',
  provider_id BIGINT DEFAULT NULL COMMENT 'LLM Provider ID',
  provider_code VARCHAR(30) DEFAULT NULL COMMENT 'LLM Provider Code',
  character_profile TEXT DEFAULT NULL COMMENT '角色设定',
  user_id BIGINT COMMENT '创建者用户ID（null=系统级）',
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL
);

-- H2 兼容的索引创建（照 skill/file_asset 表惯例）：H2 的索引名是 schema 级唯一，而 MySQL 是表级，
-- 原内联索引名 idx_user_id 与 conversation 表重名会导致本表建表失败（全新库执行 schema.sql 时 agent_config 缺失）
CREATE INDEX IF NOT EXISTS idx_agent_config_user ON agent_config(user_id);
CREATE INDEX IF NOT EXISTS idx_agent_config_enabled ON agent_config(enabled);
CREATE INDEX IF NOT EXISTS idx_agent_config_sort ON agent_config(sort_order);

-- ============================================================
-- LLM Provider 配置表（多模型平台适配）
-- ============================================================
-- ★ Provider 由用户在 LLM管理 页面手动创建，不再初始化默认数据
CREATE TABLE IF NOT EXISTS llm_provider (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  code VARCHAR(30) NOT NULL UNIQUE COMMENT 'Provider编码：deepseek/openai/anthropic/ollama/custom',
  name VARCHAR(100) NOT NULL COMMENT '显示名称，如 DeepSeek / OpenAI / Claude',
  base_url VARCHAR(300) NOT NULL COMMENT 'API Base URL，如 https://api.deepseek.com',
  api_key VARCHAR(200) COMMENT 'API Key（可加密存储，为空时从 sys_config 兜底读取）',
  default_model VARCHAR(100) COMMENT '该 Provider 的默认模型名',
  model_list TEXT COMMENT '可用模型列表 JSON 数组，如 ["deepseek-v4-pro","deepseek-v4-flash"]',
  extra_config TEXT COMMENT '扩展配置 JSON（如火山引擎 AccessKey/SecretKey、联网搜索 API Key 等平台增强能力凭证）',
  request_template VARCHAR(30) DEFAULT 'deepseek' COMMENT '请求模板类型：deepseek / openai / anthropic / ollama / custom / volcengine',
  is_default BOOLEAN DEFAULT 0 COMMENT '是否为默认 Provider',
  enabled BOOLEAN DEFAULT 1 COMMENT '是否启用',
  sort_order INT DEFAULT 0 COMMENT '排序号',
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL
);

-- agent_config 表新增 provider_id 字段（用于绑定 Agent → LLM Provider）
-- H2 不支持 IF NOT EXISTS 的 ALTER TABLE ADD COLUMN，使用 MySQL/MariaDB 语法
-- ALTER TABLE agent_config ADD COLUMN IF NOT EXISTS provider_id BIGINT DEFAULT 1 COMMENT 'LLM Provider ID，关联 llm_provider.id' AFTER is_builtin;

-- 初始化默认编码助手 Agent（内置，不可修改删除）
INSERT INTO agent_config (id, name, description, avatar, system_prompt, tool_names, model_name, thinking_mode, execution_mode, temperature, work_dir, sort_order, enabled, is_default, is_builtin, provider_id, provider_code, character_profile, created_at, updated_at)
VALUES (1, 'AI 助手', '默认的AI编程助手，拥有全部工具', '🤖', NULL, NULL, 'deepseek-v4-flash', 'non-thinking', 'manual', 0.3, NULL, 1, 1, 1, 1, 1, NULL, NULL, NOW(), NOW());

-- 新增 SETTING 菜单：智能体
INSERT INTO sys_menu (id, name, path, icon, parent_id, sort_order, menu_type) VALUES
(11, '智能体', '/agent-config', 'RobotOutlined', NULL, 5, 'SETTING');

-- ============================================================
-- MCP 外部服务器配置表（MCP Client 方向）
-- ============================================================
-- ★ 用于配置 CodeCraft 作为 MCP Client 连接的外部 MCP Server（http / stdio 两种传输）
CREATE TABLE IF NOT EXISTS mcp_server (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(100) NOT NULL COMMENT '服务器名称（展示用），如 GitHub',
  type VARCHAR(20) DEFAULT 'http' COMMENT '传输类型：http=Streamable HTTP, stdio=本地进程',
  url VARCHAR(500) COMMENT 'http 类型：MCP 端点 URL，如 http://localhost:3001/mcp',
  command VARCHAR(500) COMMENT 'stdio 类型：启动命令，如 npx -y @modelcontextprotocol/server-github',
  headers TEXT COMMENT '自定义请求头 JSON，如 {"Authorization":"Bearer xxx"}',
  tool_prefix VARCHAR(50) DEFAULT '' COMMENT '工具名前缀（防冲突），如 github_，空则用服务器名小写',
  permission_level VARCHAR(20) DEFAULT 'SAFE' COMMENT '权限档位：SAFE=只读 / DATA=可写数据 / HIGH_RISK=高危（写文件、执行命令等）',
  enabled BOOLEAN DEFAULT 0 COMMENT '是否启用：1=启用, 0=停用',
  auto_register BOOLEAN DEFAULT 1 COMMENT '启用时是否自动注册其工具到 ToolRegistry：1=是, 0=否',
  created_at DATETIME NOT NULL COMMENT '创建时间',
  updated_at DATETIME NOT NULL COMMENT '更新时间'
);

-- 管理员分配智能体菜单
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r, sys_menu m WHERE r.code = 'admin' AND m.id = 11;

-- 新增 SETTING 菜单：技能
INSERT INTO sys_menu (id, name, path, icon, parent_id, sort_order, menu_type) VALUES
(12, '技能', '/skill-manage', 'ToolOutlined', NULL, 4, 'SETTING');

-- 管理员分配技能菜单
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r, sys_menu m WHERE r.code = 'admin' AND m.id = 12;

-- 新增 SETTING 菜单：协作
INSERT INTO sys_menu (id, name, path, icon, parent_id, sort_order, menu_type) VALUES
(13, '协作', '/p2p', 'LinkOutlined', NULL, 3, 'SETTING');

-- 管理员分配协作菜单
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r, sys_menu m WHERE r.code = 'admin' AND m.id = 13;

-- 新增 SETTING 菜单：数据管理（重置所有数据）
INSERT INTO sys_menu (id, name, path, icon, parent_id, sort_order, menu_type) VALUES
(14, '数据管理', '/system-setting', 'DeleteOutlined', NULL, 8, 'SETTING');

-- 管理员分配数据管理菜单
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r, sys_menu m WHERE r.code = 'admin' AND m.id = 14;

-- 新增 SETTING 菜单：MCP 服务器（外部 MCP Server 配置与连接管理）
INSERT INTO sys_menu (id, name, path, icon, parent_id, sort_order, menu_type) VALUES
(15, 'MCP 服务器', '/mcp-config', 'ApiOutlined', NULL, 9, 'SETTING');

-- 管理员分配 MCP 服务器菜单
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r, sys_menu m WHERE r.code = 'admin' AND m.id = 15;

-- 新增 SETTING 菜单：踩坑经验（成长体系管理页面）
INSERT INTO sys_menu (id, name, path, icon, parent_id, sort_order, menu_type) VALUES
(16, '踩坑经验', '/lesson-manage', 'BookOutlined', NULL, 10, 'SETTING');

-- 管理员分配踩坑经验菜单
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r, sys_menu m WHERE r.code = 'admin' AND m.id = 16;

-- ============================================================
-- Agent 后台任务表（用于追踪流式任务状态、支持页面刷新后重连）
-- ============================================================
CREATE TABLE IF NOT EXISTS agent_task (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  conversation_id BIGINT,
  status VARCHAR(20) NOT NULL DEFAULT 'running',
  iteration INT DEFAULT 0,
  max_iterations INT DEFAULT 50,
  error_message TEXT,
  event_count INT DEFAULT 0,
  pending_question_uuid VARCHAR(36),
  pending_question_text TEXT,
  agent_config_id BIGINT,
  task_no VARCHAR(32),
  input TEXT,
  result TEXT,
  progress INT DEFAULT 0,
  work_dir VARCHAR(500),
  priority INT DEFAULT 5,
  retry_count INT DEFAULT 0,
  max_retry INT DEFAULT 2,
  started_at DATETIME,
  finished_at DATETIME,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_agent_task_conv_id ON agent_task(conversation_id);
CREATE INDEX IF NOT EXISTS idx_agent_task_status ON agent_task(status);
CREATE INDEX IF NOT EXISTS idx_agent_task_agent_status ON agent_task(agent_config_id, status);

-- ============================================================
-- P2P 聊天记录表
-- ============================================================
CREATE TABLE IF NOT EXISTS p2p_chat_message (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    peer_id VARCHAR(64) NOT NULL,
    sender_name VARCHAR(100) DEFAULT '',
    content TEXT NOT NULL,
    direction VARCHAR(10) NOT NULL,
    message_type VARCHAR(20) DEFAULT 'chat',
    agent_config_id BIGINT DEFAULT NULL,
    agent_name VARCHAR(100) DEFAULT NULL,
    file_name VARCHAR(255) DEFAULT NULL,
    file_size BIGINT DEFAULT NULL,
    mime_type VARCHAR(100) DEFAULT NULL,
    file_category VARCHAR(20) DEFAULT NULL,
    transfer_id VARCHAR(36) DEFAULT NULL,
    file_status VARCHAR(20) DEFAULT NULL,
    local_path VARCHAR(500) DEFAULT NULL,
    created_at DATETIME NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_p2p_msg_peer ON p2p_chat_message(peer_id);
CREATE INDEX IF NOT EXISTS idx_p2p_msg_time ON p2p_chat_message(created_at);

-- ============================================================
-- P2P Agent 授权记录表
-- ============================================================
CREATE TABLE IF NOT EXISTS p2p_agent_authorization (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    peer_id VARCHAR(64) NOT NULL COMMENT '对方机器特征码',
    agent_config_id BIGINT NOT NULL COMMENT '被授权的Agent配置ID',
    agent_name VARCHAR(100) DEFAULT '' COMMENT 'Agent名称（冗余，P2P两端独立）',
    agent_description VARCHAR(500) DEFAULT '' COMMENT 'Agent描述（冗余）',
    agent_avatar VARCHAR(255) DEFAULT '🤖' COMMENT 'Agent头像（冗余；emoji 或本地图片 URL）',
    user_id BIGINT DEFAULT NULL COMMENT '授权用户ID',
    direction VARCHAR(10) NOT NULL COMMENT '方向：sent=我授权给对方, received=对方授权给我',
    status VARCHAR(10) NOT NULL DEFAULT 'active' COMMENT 'active / cancelled',
    created_at DATETIME NOT NULL,
    cancelled_at DATETIME
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_paa_peer_agent_dir ON p2p_agent_authorization(peer_id, agent_config_id, direction);

-- ============================================================
-- P2P Agent 会话映射表（peerId+agentId → conversationId）
-- ============================================================
CREATE TABLE IF NOT EXISTS p2p_agent_conversation (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    peer_id VARCHAR(64) NOT NULL COMMENT '调用方机器特征码',
    agent_config_id BIGINT NOT NULL COMMENT '使用的Agent配置ID',
    conversation_id BIGINT NOT NULL COMMENT '本机conversation表的会话ID',
    created_at DATETIME NOT NULL,
    updated_at DATETIME NOT NULL
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_pac_peer_agent ON p2p_agent_conversation(peer_id, agent_config_id);

-- ============================================================
-- P2P 已知节点表（握手记录 + 连接认证信任）
-- 批次 18：原先由 P2pKnownPeerMapper.xml 的 createTableIfNotExists 在启动时建表，现归并到此
-- ============================================================
CREATE TABLE IF NOT EXISTS p2p_known_peer (
    peer_id VARCHAR(64) PRIMARY KEY,
    name VARCHAR(100) DEFAULT '',
    remark VARCHAR(100) DEFAULT '',
    address VARCHAR(200) DEFAULT '',
    cert_fingerprint VARCHAR(255) DEFAULT '',
    public_key TEXT,
    trusted INT DEFAULT 0,
    permissions VARCHAR(100) DEFAULT 'chat,file,agent',
    first_connected_at DATETIME,
    last_connected_at DATETIME,
    connect_count INT DEFAULT 0
);

-- ============================================================
-- 成长体系：踩坑经验表（lesson）
-- 记录 LLM 执行过程中的失败与解法，支持按需检索（不注入上下文）
-- ============================================================
CREATE TABLE IF NOT EXISTS lesson (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY,
  project_key     VARCHAR(64)  NOT NULL COMMENT '项目标识（隔离第一维度，取项目根目录名）',
  tool_name       VARCHAR(64)  NOT NULL COMMENT '工具名：command/file_writer/mcp_server_manager...',
  error_category  VARCHAR(32)  NOT NULL COMMENT '错误类别：COMPILE/DEPENDENCY/NETWORK/AUTH/MCP_HANDSHAKE/SQL/PARAM/ENV/OTHER',
  error_code      VARCHAR(128) NOT NULL COMMENT '归一化错误码：NoClassDefFoundError/ECONNREFUSED/401...',
  error_signature VARCHAR(64)  NOT NULL COMMENT '指纹：md5(projectKey|tool|category|code|paramsHash)，同坑去重',
  symptom         VARCHAR(512) NOT NULL COMMENT '失败现象',
  root_cause      VARCHAR(1024) COMMENT '根因',
  solution        VARCHAR(2048) NOT NULL COMMENT '解法（支持{变量占位符}）',
  params_json     TEXT COMMENT '变量参数JSON：[{"name":"缺失依赖","value":"starter-web"}]',
  applicable_cond VARCHAR(512) COMMENT '适用条件（自然语言约束）',
  keywords        VARCHAR(512) COMMENT '标签，空格分隔，兜底检索用',
  status          TINYINT DEFAULT 0 COMMENT '状态：0=草稿 1=有效 2=隐藏',
  source          VARCHAR(16) DEFAULT 'auto' COMMENT '来源：auto=自动捕获 / llm=LLM主动记录 / manual=人工沉淀',
  hit_count       INT DEFAULT 0 COMMENT '被检索命中次数',
  success_count   INT DEFAULT 0 COMMENT '应用后有效次数',
  fail_count      INT DEFAULT 0 COMMENT '应用后仍失败次数',
  type            VARCHAR(16) DEFAULT 'FAILURE' COMMENT '经验类型：FAILURE=失败经验 / DETOUR=弯路经验（P1）',
  goal            VARCHAR(256) COMMENT 'DETOUR 专用：任务目标（检索维度，P1）',
  env_params      VARCHAR(512) COMMENT '环境参数 JSON：{"os":"windows"}（P2：记录时自动附加，检索异环境降权）',
  created_at      DATETIME NOT NULL COMMENT '创建时间',
  updated_at      DATETIME NOT NULL COMMENT '更新时间'
);

-- P1 弯路通道：已有库兼容（H2 2.x ADD COLUMN IF NOT EXISTS）
ALTER TABLE lesson ADD COLUMN IF NOT EXISTS type VARCHAR(16) DEFAULT 'FAILURE' COMMENT '经验类型：FAILURE=失败经验 / DETOUR=弯路经验';
ALTER TABLE lesson ADD COLUMN IF NOT EXISTS goal VARCHAR(256) COMMENT 'DETOUR 专用：任务目标（检索维度）';
CREATE INDEX IF NOT EXISTS idx_lesson_type ON lesson(project_key, type);
-- P2 环境参数检索：已有库兼容
ALTER TABLE lesson ADD COLUMN IF NOT EXISTS env_params VARCHAR(512) COMMENT '环境参数 JSON：{"os":"windows"}';

-- ============================================================
-- P0 归一化管线：LLM 语义归一化缓存表
-- key = md5(toolName|errorText前512)，不含参数（类别/错误码与参数解耦）
-- 命中缓存直接回写草稿，避免重复调 LLM；TTL 由 Service 清理（默认 7 天）
-- ============================================================
CREATE TABLE IF NOT EXISTS lesson_norm_cache (
  cache_key       VARCHAR(64)  PRIMARY KEY COMMENT '缓存键：md5(toolName|errorText前512)',
  error_category  VARCHAR(32)  NOT NULL COMMENT '语义归一化错误类别',
  error_code      VARCHAR(128) NOT NULL COMMENT '语义归一化稳定短码',
  tool_name       VARCHAR(64)  NOT NULL COMMENT '工具名',
  root_cause      VARCHAR(1024) COMMENT '根因（LLM 提炼，可空）',
  solution        VARCHAR(2048) COMMENT '解法（可空：归一化不强求解法，主要靠 C2 复盘）',
  created_at      DATETIME NOT NULL COMMENT '创建时间',
  updated_at      DATETIME NOT NULL COMMENT '最后命中时间'
);

-- ============================================================
-- P0 归一化管线：规则自学习表（P0 简化版：只沉淀不淘汰）
-- LLM 归一化成功时沉淀 (报错文本片段 → 类别+短码)；提取时规则表优先命中
-- 同一 text_pattern 的 LLM 结果一致 ≥2 次 → status 转正（P2 完整闭环）
-- ============================================================
CREATE TABLE IF NOT EXISTS lesson_rule (
  id              BIGINT AUTO_INCREMENT PRIMARY KEY,
  text_pattern    VARCHAR(512) NOT NULL COMMENT '报错文本包含片段（转小写归一化）',
  error_category  VARCHAR(32)  NOT NULL COMMENT '错误类别',
  error_code      VARCHAR(128) NOT NULL COMMENT '稳定短码',
  hit_count       INT DEFAULT 0 COMMENT '沉淀次数（同 pattern 再次被 LLM 产出时 +1）',
  match_hit_count INT DEFAULT 0 COMMENT '提取命中次数（归一化时实际匹配到该规则时 +1，P2 使用度追踪）',
  source          VARCHAR(16) DEFAULT 'llm' COMMENT '来源：llm=LLM沉淀 / manual=人工',
  status          TINYINT DEFAULT 0 COMMENT '状态：0=候选 1=转正',
  created_at      DATETIME NOT NULL,
  updated_at      DATETIME NOT NULL
);
-- P2 使用度追踪：已有库兼容（match_hit_count 列）
ALTER TABLE lesson_rule ADD COLUMN IF NOT EXISTS match_hit_count INT DEFAULT 0 COMMENT '提取命中次数（归一化时实际匹配到该规则时 +1）';
-- L3 修复：text_pattern 唯一约束（防并发重复插入；learnRule 捕获 DuplicateKey 降级计数转正）
CREATE UNIQUE INDEX IF NOT EXISTS uk_rule_pattern ON lesson_rule(text_pattern);
-- L6 修复：删除冗余非唯一索引（uk_rule_pattern 唯一索引已覆盖 text_pattern 查询用途；已有库兼容清理）
DROP INDEX IF EXISTS idx_rule_pattern;

-- H2 兼容的索引创建（照 skill 表惯例：内联 INDEX 在 H2 MODE=MySQL 下部分不支持）
CREATE UNIQUE INDEX IF NOT EXISTS uk_lesson_signature ON lesson(error_signature);
CREATE INDEX IF NOT EXISTS idx_lesson_scope ON lesson(project_key, tool_name, error_category, error_code);
CREATE INDEX IF NOT EXISTS idx_lesson_status ON lesson(status);
CREATE INDEX IF NOT EXISTS idx_lesson_hit ON lesson(hit_count);

-- ============================================================
-- Phase 20：外部数据库连接配置表
-- ============================================================
-- ★ execute_sql 工具通过 connection 参数指定外部连接执行 SQL（用户提供 IP/账号密码的业务库），
--   不传 connection 时仍连 CodeCraft 自身系统库（向后兼容）。
CREATE TABLE IF NOT EXISTS db_connection (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  name VARCHAR(100) NOT NULL COMMENT '连接名称（execute_sql connection 参数用），如 订单库',
  db_type VARCHAR(20) NOT NULL DEFAULT 'mysql' COMMENT '数据库类型：mysql / postgresql / h2',
  host VARCHAR(200) COMMENT '主机地址（h2 file 模式可空，路径放 database_name）',
  port INT COMMENT '端口（mysql 默认 3306 / postgresql 默认 5432）',
  database_name VARCHAR(200) COMMENT '数据库名（h2 file 模式为 .mv.db 文件路径）',
  username VARCHAR(100) COMMENT '用户名',
  password_encrypted TEXT COMMENT '密码（AES-GCM 加密存储，API 不回显明文）',
  extra_params VARCHAR(500) COMMENT 'JDBC URL 附加参数，如 useSSL=false&serverTimezone=Asia/Shanghai',
  enabled BOOLEAN DEFAULT 1 COMMENT '是否启用：1=启用 0=停用',
  user_id BIGINT COMMENT '归属用户（null=系统级共享，所有用户可见）',
  created_at DATETIME NOT NULL COMMENT '创建时间',
  updated_at DATETIME NOT NULL COMMENT '更新时间'
);

-- 新增 SETTING 菜单：数据库连接（外部业务库连接管理）
INSERT INTO sys_menu (id, name, path, icon, parent_id, sort_order, menu_type) VALUES
(17, '数据库连接', '/db-connections', 'DatabaseOutlined', NULL, 11, 'SETTING');

-- 管理员分配数据库连接菜单
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r, sys_menu m WHERE r.code = 'admin' AND m.id = 17;

-- 新增 SETTING 菜单：文件管理（图片文件资产——普通用户可用，仅本人数据）
INSERT INTO sys_menu (id, name, path, icon, parent_id, sort_order, menu_type) VALUES
(18, '文件管理', '/file-manage', 'FolderOpenOutlined', NULL, 12, 'SETTING');

-- 分配文件管理菜单：管理员 + 普通用户（页面本身按"仅本人"隔离数据）
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r, sys_menu m WHERE r.code IN ('admin', 'user') AND m.id = 18;

-- ============================================================
-- 文件资产模块（vision-files-api M2）：file_asset + file_reference 两表
-- 文件本体与"被会话/消息引用"分离：删除会话时按"引用归零"判定是否删除文件本体
-- （不建 DB 外键：远端删除需应用层参与，级联由 FileAssetService 显式处理）
-- ============================================================
CREATE TABLE IF NOT EXISTS file_asset (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  file_id VARCHAR(100) COMMENT '远端 Files API 文件ID（file-api-...；local 存储为 NULL）',
  provider_code VARCHAR(30) COMMENT '所属 LLM Provider code（local 存储为 NULL）',
  user_id BIGINT NOT NULL COMMENT '上传用户ID',
  filename VARCHAR(512) NOT NULL COMMENT '文件名（≤512）',
  display_name VARCHAR(512) COMMENT '本地显示名（重命名用，可空；空时显示 filename）',
  mime_type VARCHAR(100) COMMENT 'MIME（由内容魔数判定，如 image/png）',
  size BIGINT NOT NULL COMMENT '字节数',
  local_path VARCHAR(500) NOT NULL COMMENT '本地副本文件名（位于 file-asset.store.dir 目录内）',
  storage_type VARCHAR(16) DEFAULT 'cloud' COMMENT '存储类型：cloud=云端 Files API（图片）/ local=本地存储（文档）',
  source VARCHAR(20) DEFAULT 'upload' COMMENT '来源：upload/paste',
  status VARCHAR(20) DEFAULT 'active' COMMENT 'active/deleted/orphan',
  orphan_retry_count INT DEFAULT 0 COMMENT 'orphan 补偿重试次数（远端删除失败累计；超阈值保留告警）',
  expires_at DATETIME COMMENT '远端过期时间（永久策略下恒为 NULL，字段保留兼容）',
  created_at DATETIME NOT NULL COMMENT '上传时间'
);

CREATE TABLE IF NOT EXISTS file_reference (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  file_asset_id BIGINT NOT NULL COMMENT '关联 file_asset.id',
  conversation_id BIGINT NOT NULL COMMENT '引用所在会话',
  message_id BIGINT COMMENT '引用所在用户消息ID（发送时回填；供历史消息回显）',
  created_at DATETIME NOT NULL COMMENT '引用建立时间'
);

-- H2 兼容的索引创建（照 lesson/db_connection 表惯例：内联 INDEX 在 H2 MODE=MySQL 下部分不支持）
CREATE INDEX IF NOT EXISTS idx_file_asset_user ON file_asset(user_id);
CREATE INDEX IF NOT EXISTS idx_file_asset_fid ON file_asset(file_id);
CREATE INDEX IF NOT EXISTS idx_file_asset_status ON file_asset(status);
CREATE INDEX IF NOT EXISTS idx_file_ref_asset ON file_reference(file_asset_id);
CREATE INDEX IF NOT EXISTS idx_file_ref_conv ON file_reference(conversation_id);
CREATE INDEX IF NOT EXISTS idx_file_ref_msg ON file_reference(message_id);

-- ============================================================
-- M7（文档附件统一）：storage_type 区分云端/本地
-- 文档类附件（pdf/word/excel/文本/代码）改为本地存储（local），不上传 Files API；
-- 图片仍为云端（cloud）。local 资产无远端信息，file_id/provider_code 放开 NOT NULL。
-- 老库由下方 ALTER 迁移（新库 CREATE 定义已同步；重复执行由 continue-on-error 容忍）
-- ============================================================
ALTER TABLE file_asset ADD COLUMN IF NOT EXISTS storage_type VARCHAR(16) DEFAULT 'cloud' COMMENT '存储类型：cloud=云端 Files API（图片）/ local=本地存储（文档）';
-- H2 标准语法：放开 NOT NULL（local 文档无远端 file_id/provider）
ALTER TABLE file_asset ALTER COLUMN file_id DROP NOT NULL;
ALTER TABLE file_asset ALTER COLUMN provider_code DROP NOT NULL;
-- H2 兼容的独立索引（避免内联 INDEX 跨表重名坑）
CREATE INDEX IF NOT EXISTS idx_file_asset_storage ON file_asset(storage_type);

-- ============================================================
-- P3 收尾：orphan 补偿重试计数（远端删除失败后的补偿任务用）
-- 老库由下方 ALTER 迁移（新库 CREATE 定义已同步；重复执行由 continue-on-error 容忍）
-- ============================================================
ALTER TABLE file_asset ADD COLUMN IF NOT EXISTS orphan_retry_count INT DEFAULT 0 COMMENT 'orphan 补偿重试次数（远端删除失败累计；超阈值保留告警）';

-- ============================================================
-- 会话消息 turnId 列补录（历史缺失修复）
-- 原因：turn_id 列此前仅由 DeepSeekServiceImpl.afterPropertiesSet 程序化 ALTER 添加，
-- schema.sql 未收录；纯 schema.sql 建库场景（如冒烟测试 H2 内存库）缺列导致写入失败。
-- 老库由下方 ALTER 迁移（新库 CREATE 定义已同步；重复执行由 continue-on-error 容忍）。
-- ============================================================
ALTER TABLE conversation_message ADD COLUMN IF NOT EXISTS turn_id VARCHAR(50) COMMENT '前端生成的turnId，用于匹配回滚快照';

-- ============================================================
-- 历史记录显示修复：桌面截图注入消息标记（conversation_message.message_type）
-- 原因：自动注入的 user 消息（role=user，供 API 消息还原）不应在前端渲染为用户气泡；
-- 前端按 message_type='desktop_inject' 跳过聚合打断，将其截图资产归并到宿主 AI 消息回显。
-- 老库由下方 ALTER 迁移（新库 CREATE 定义已同步；重复执行由 continue-on-error 容忍）；
-- 存量旧数据回填由 DeepSeekServiceImpl.afterPropertiesSet 幂等执行。
-- ============================================================
ALTER TABLE conversation_message ADD COLUMN IF NOT EXISTS message_type VARCHAR(32) DEFAULT NULL COMMENT '消息类型：NULL=普通消息，desktop_inject=桌面截图自动注入（前端不渲染为用户气泡）';

-- ============================================================
-- DeepSeek latest_reminder 用户元信息（每轮 user 消息一条）
-- 仅 DeepSeek 适配器下发；其他 Provider 在请求出口统一过滤。
-- 老库由下方 ALTER 迁移（新库 CREATE 定义已同步；重复执行由 continue-on-error 容忍）。
-- ============================================================
ALTER TABLE conversation_message ADD COLUMN IF NOT EXISTS latest_reminder LONGTEXT COMMENT 'DeepSeek latest_reminder 内容（每轮用户消息一条）';

-- ============================================================
-- 工具结果结构化状态落库（2026-12-07）
-- 原因：工具卡片/成长体系/台账过去只能从正文前缀「猜」成败，工具一改措辞就误判；
-- 状态随消息落库后，历史会话回放与实时流走同一份事实（前端优先读 tool_status，
-- 为 NULL 时才回退旧前缀表，存量数据无需回填）。
-- tool_error_code 只记粗类别（失败类别而非失败清单），新增编码的唯一理由是「要跑不同处理逻辑」。
-- 老库由下方 ALTER 迁移（新库 CREATE 定义已同步；重复执行由 continue-on-error 容忍）。
-- ============================================================
ALTER TABLE conversation_message ADD COLUMN IF NOT EXISTS tool_status VARCHAR(16) DEFAULT NULL COMMENT '工具结果结构化状态：success/error/cancelled；NULL=历史数据';
ALTER TABLE conversation_message ADD COLUMN IF NOT EXISTS tool_error_code VARCHAR(64) DEFAULT NULL COMMENT '工具结果结构化错误码；NULL=非失败或历史数据';

-- ============================================================
-- 侧边栏菜单结构整理（2026-09-23）：分组(menu_type)/排序(sort_order)/命名优化
-- 设计：4 组结构 —— 对话(LINK) / AI 能力(AI) / 数据与工具(TOOL) / 系统(SYSTEM)，底部菜单(MANAGE)
-- 条件式幂等迁移：仅当记录仍为旧值时更新，不覆盖用户后续自定义；重复执行无副作用
-- （前端 Layout.vue / MenuPermissionView.vue 已同步支持菜单组配置）
-- ============================================================
-- 「对话」（LINK）：仅排序
UPDATE sys_menu SET sort_order = 1 WHERE id = 4 AND menu_type = 'LINK';
-- 「AI 能力」（AI）：智能体 / 技能 / MCP 服务器 / 定时任务 / 踩坑经验
UPDATE sys_menu SET menu_type = 'AI', sort_order = 1 WHERE id = 11 AND menu_type = 'SETTING';
UPDATE sys_menu SET menu_type = 'AI', sort_order = 2 WHERE id = 12 AND menu_type = 'SETTING';
UPDATE sys_menu SET menu_type = 'AI', sort_order = 3 WHERE id = 15 AND menu_type = 'SETTING';
UPDATE sys_menu SET menu_type = 'AI', sort_order = 4 WHERE id = 9  AND menu_type = 'SETTING';
UPDATE sys_menu SET menu_type = 'AI', sort_order = 5 WHERE id = 16 AND menu_type = 'SETTING';
-- 「数据与工具」（TOOL）：数据库连接 / 文件管理 / 设备互联（原“协作”）
UPDATE sys_menu SET menu_type = 'TOOL', sort_order = 1 WHERE id = 17 AND menu_type = 'SETTING';
UPDATE sys_menu SET menu_type = 'TOOL', sort_order = 2 WHERE id = 18 AND menu_type = 'SETTING';
UPDATE sys_menu SET menu_type = 'TOOL', sort_order = 3, name = '设备互联' WHERE id = 13 AND menu_type = 'SETTING' AND name = '协作';
-- 「系统」（SYSTEM）：模型配置（原“配置”）/ 运行日志 / 数据管理
UPDATE sys_menu SET menu_type = 'SYSTEM', sort_order = 1, name = '模型配置' WHERE id = 8 AND menu_type = 'SETTING' AND name = '配置';
UPDATE sys_menu SET menu_type = 'SYSTEM', sort_order = 2 WHERE id = 10 AND menu_type = 'SETTING';
UPDATE sys_menu SET menu_type = 'SYSTEM', sort_order = 3 WHERE id = 14 AND menu_type = 'SETTING';
-- 底部（MANAGE）：个人信息 / 用户管理 / 菜单权限管理
UPDATE sys_menu SET sort_order = 1 WHERE id = 7 AND menu_type = 'MANAGE';
UPDATE sys_menu SET sort_order = 2 WHERE id = 5 AND menu_type = 'MANAGE';
UPDATE sys_menu SET sort_order = 3 WHERE id = 6 AND menu_type = 'MANAGE';
-- 附带修复：普通用户角色补上「AI 助手」（历史分配语句按旧名'编码助手'断链；初始化语句已同步修正）
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r, sys_menu m WHERE r.code = 'user' AND m.id = 4;

-- ============================================================
-- 头像上传支持：agent_config.avatar 列扩容（VARCHAR(20) → VARCHAR(255)）
-- 原因：头像支持上传本地图片，avatar 列需存储形如 /api/avatar/file/<uuid>.<ext> 的本地 URL，
--      原 VARCHAR(20) 仅够存 emoji，存 URL 会被截断。
-- 老库由下方 ALTER 迁移（新库 CREATE 定义已同步为 VARCHAR(255)；重复执行由 continue-on-error 容忍）。
-- ============================================================
ALTER TABLE agent_config ALTER COLUMN avatar SET DATA TYPE VARCHAR(255);
-- MySQL/MariaDB 语法兜底（H2 下该句报语法错误但被 continue-on-error 容忍，不影响启动）
ALTER TABLE agent_config MODIFY COLUMN avatar VARCHAR(255);

-- ============================================================
-- 成本可观测：LLM 调用用量记录（每次 API 请求一条，含工具循环内每一轮）
-- 数据来源：Provider 响应的 usage 字段（OpenAI 兼容协议）
--   prompt_tokens / completion_tokens / total_tokens
--   prompt_cache_hit_tokens / prompt_cache_miss_tokens（DeepSeek 缓存明细）
--   completion_tokens_details.reasoning_tokens（思考链 token，部分 Provider 提供）
-- 用途：成本看板、缓存命中率诊断、按模型/时间/会话维度统计
-- 归并口径：同一次用户提问在工具循环里会发起多次请求，靠 turn_id（前端 ChatRequest.turnId）聚合成「一轮」
-- 生命周期：不加外键，但删除会话时由 ConversationServiceImpl 显式级联清理该会话的记录
--          （否则成本看板会留下「会话#N（已删除）」幽灵分组，用户也无从定位）
-- ============================================================
CREATE TABLE IF NOT EXISTS llm_token_usage (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  conversation_id BIGINT COMMENT '会话ID（可空：后台任务/定时任务无归属会话时为空）',
  turn_id VARCHAR(64) COMMENT '前端生成的轮次ID（一次用户提问一个，用于把工具循环多轮请求归并成「一轮对话」）',
  message_id BIGINT COMMENT '关联的 assistant 消息ID（可空：落库时尚未生成消息ID）',
  iteration INT DEFAULT 0 COMMENT '工具循环迭代轮次（0=非工具循环或未知）',
  provider VARCHAR(50) COMMENT 'Provider编码，如 deepseek / openai / anthropic',
  model VARCHAR(100) COMMENT '模型名，如 deepseek-v4-pro（请求下发的模型）',
  response_model VARCHAR(100) COMMENT '响应返回的实际模型名：与 model 不同即说明平台换了后端档位（百炼 auto 自动选档），而缓存按模型隔离不共享，换档那一发整段前缀重算；可空=Provider 未回 model 或 usage 帧丢失',
  prompt_tokens INT DEFAULT 0 COMMENT '输入 token 总数（命中+未命中）',
  prompt_raw_tokens INT COMMENT '该次请求发出前的上下文 raw 计数（messages+tools，未乘比率）——上下文锥点：与 prompt_tokens 成对，重启后用它重建「锥点+增量」计量',
  prompt_base_raw INT COMMENT '同一次请求的「可持久化表面」raw（剔除 latest_reminder 行与图片/文件块）：展示端从 DB 只能重建这部分，与 prompt_raw_tokens 成对供展示端算同口径增量',
  prompt_envelope_digest VARCHAR(64) COMMENT '该次请求的 envelope 指纹（provider|model|tools 定义的 SHA-256）：对齐 deepseek-harness「请求头变了旧锥点作废」，重启后重建锥点时一并用它校验',
  completion_tokens INT DEFAULT 0 COMMENT '输出 token 总数（含思考链）',
  total_tokens INT DEFAULT 0 COMMENT '输入+输出总 token',
  cache_hit_tokens INT DEFAULT 0 COMMENT '缓存命中输入 token（prompt_cache_hit_tokens）',
  cache_miss_tokens INT DEFAULT 0 COMMENT '缓存未命中输入 token（prompt_cache_miss_tokens）',
  reasoning_tokens INT DEFAULT 0 COMMENT '思考链 token（completion_tokens_details.reasoning_tokens）',
  cost_estimate DECIMAL(14,6) DEFAULT 0 COMMENT '估算费用（元），按该模型单价计算；NULL=模型未配置单价，不估算（≠免费）',
  pricing_period VARCHAR(10) COMMENT '计价时段：peak/off-peak；NULL=平台未启用峰谷或历史数据',
  pricing_version VARCHAR(32) COMMENT '计价口径版本（区分新旧两批数据；历史不回算）',
  unit_price_snapshot VARCHAR(200) COMMENT '当时生效的三档单价快照（JSON，审计用）',
  created_at DATETIME NOT NULL COMMENT '创建时间'
);

-- ============================================================
-- 老库迁移：llm_token_usage 增加 turn_id（按「一次用户提问」聚合成本）
-- 背景：v3.0.9 只记到 iteration（工具循环内轮次），前端无法把多轮请求归并到一次提问，
--      导致「每轮对话成本」无法在聊天页展示。turn_id 由前端下发（ChatRequest.turnId）。
-- 说明：H2 支持 IF NOT EXISTS；MySQL/MariaDB 不支持时该句报错由 continue-on-error 容忍，
--      下一句不带 IF NOT EXISTS 的写法作为 MySQL 兜底（列已存在时同样被容忍）。
-- ============================================================
ALTER TABLE llm_token_usage ADD COLUMN IF NOT EXISTS turn_id VARCHAR(64);
ALTER TABLE llm_token_usage ADD COLUMN turn_id VARCHAR(64);

-- ============================================================
-- 老库迁移：llm_token_usage 增加峰谷计价快照三列（2026-11-18）
-- 背景：DeepSeek 官方按「高峰 / 空闲」两套单价计费（空闲价 = 高峰价 50%），
--      原表只存一个 cost_estimate，事后无法区分「这笔钱是按哪个时段哪套价算的」。
-- 责任：pricing_period 记录判定结果，pricing_version 区分新旧口径（历史不回算），
--      unit_price_snapshot 存当时生效的三档单价，便于对账与审计。
-- 说明：H2 支持 IF NOT EXISTS；MySQL/MariaDB 不支持时由 continue-on-error 容忍，
--      下一句不带 IF NOT EXISTS 的写法作为 MySQL 兜底（列已存在时同样被容忍）。
-- ============================================================
ALTER TABLE llm_token_usage ADD COLUMN IF NOT EXISTS pricing_period VARCHAR(10);
ALTER TABLE llm_token_usage ADD COLUMN pricing_period VARCHAR(10);
ALTER TABLE llm_token_usage ADD COLUMN IF NOT EXISTS pricing_version VARCHAR(32);
ALTER TABLE llm_token_usage ADD COLUMN pricing_version VARCHAR(32);
ALTER TABLE llm_token_usage ADD COLUMN IF NOT EXISTS unit_price_snapshot VARCHAR(200);
ALTER TABLE llm_token_usage ADD COLUMN unit_price_snapshot VARCHAR(200);

-- ============================================================
-- 老库迁移：llm_token_usage 增加 prompt_raw_tokens（上下文锥点，2026-12-17）
-- 背景：上下文 token 计量改为「会话锥点（最近一次真实 usage 的 prompt_tokens）+ 同口径 raw 有符号增量」，
--      锥点只有存在内存里才能算增量；进程重启后需要从最近一条用量记录里把「那次请求的 raw」找回来。
--      历史数据没有这一列（NULL）→ 重建不出锥点，自动回退 raw×比率的兵底口径，不影响使用。
-- 说明：H2 支持 IF NOT EXISTS；MySQL/MariaDB 不支持时该句报错由 continue-on-error 容忍，
--      下一句不带 IF NOT EXISTS 的写法作为 MySQL 兜底。
-- ============================================================
ALTER TABLE llm_token_usage ADD COLUMN IF NOT EXISTS prompt_raw_tokens INT;
ALTER TABLE llm_token_usage ADD COLUMN prompt_raw_tokens INT;

-- 老库迁移：llm_token_usage 增加 prompt_base_raw（展示端同口径锥点快照，2026-12-17）
-- 背景：展示端从 DB 重建的上下文不含 latest_reminder / 图片块等瞬态内容，必须用同口径的 base 快照做增量，
--      否则显示值会系统性偏低。历史数据为 NULL → 展示端退回用 prompt_raw_tokens 当 base（偏差小、不影响使用）。
-- 说明：H2 支持 IF NOT EXISTS；MySQL/MariaDB 不支持时该句报错由 continue-on-error 容忍，
--      下一句不带 IF NOT EXISTS 的写法作为 MySQL 兜底。
-- ============================================================
ALTER TABLE llm_token_usage ADD COLUMN IF NOT EXISTS prompt_base_raw INT;
ALTER TABLE llm_token_usage ADD COLUMN prompt_base_raw INT;

-- 老库迁移：llm_token_usage 增加 prompt_envelope_digest（请求头指纹，2026-12-17）
-- 背景：对齐 deepseek-harness「提供方用量只在规范请求头完全相同时才可复用」：换模型/换工具集/改配置后
--      旧锥点必须作废；指纹随用量落库后，重启重建的锥点与内存期的锥点行为一致。
--      历史数据为 NULL → 不校验指纹（与旧行为一致）。
ALTER TABLE llm_token_usage ADD COLUMN IF NOT EXISTS prompt_envelope_digest VARCHAR(64);
ALTER TABLE llm_token_usage ADD COLUMN prompt_envelope_digest VARCHAR(64);

-- ============================================================
-- 老库迁移：llm_token_usage 增加 response_model（响应实际模型，2026-12-30）
-- 背景：百炼 Token Plan 的 auto 由平台按任务复杂度在 经济/均衡/性能 之间自动选档，
--      而官方文档明确「缓存数据存在模型间隔离，不会共享」——换档那一发整段前缀按未命中
--      重新 prefill（实测 54 万 token / TTFB 33 秒）。原表只有请求下发的 model，
--      导不出「换池」，使「auto 换档」与「上下文被改写」两类断裂在日志里无法区分。
--      历史数据为 NULL → 前端不显示路由信息（不影响其他统计）。
-- 说明：H2 支持 IF NOT EXISTS；MySQL/MariaDB 不支持时该句报错由 continue-on-error 容忍，
--      下一句不带 IF NOT EXISTS 的写法作为 MySQL 兜底。
-- ============================================================
ALTER TABLE llm_token_usage ADD COLUMN IF NOT EXISTS response_model VARCHAR(100);
ALTER TABLE llm_token_usage ADD COLUMN response_model VARCHAR(100);

-- ============================================================
-- 新增 SYSTEM 菜单：成本看板（LLM 用量与费用统计，只读页面）
-- 数据来源 llm_token_usage 表；不含敏感信息，故管理员与普通用户都开放
-- ⚠️ menu_type 必须是 SYSTEM：经典版 Layout 只请求 LINK / AI / TOOL / SYSTEM / MANAGE
--    五组（见 frontend/src/layouts/Layout.vue 的 MENU_GROUPS），
--    写 SETTING 会导致该菜单在任何分组下都不渲染 —— 页面和路由都在，但用户点不到。
-- ============================================================
INSERT INTO sys_menu (id, name, path, icon, parent_id, sort_order, menu_type) VALUES
(19, '成本看板', '/token-usage', 'BarChartOutlined', NULL, 13, 'SYSTEM');

-- 老库迁移：早期把成本看板写成了 SETTING（旧版侧栏没有该分组，菜单不可见），这里改回 SYSTEM。
-- 只在「id 与名称都对得上、且当前值仍是 SETTING」时改：
-- 避免覆盖管理员在「菜单权限」里手工调整过的类型，也避免 id 被其它菜单复用时的误伤。
UPDATE sys_menu SET menu_type = 'SYSTEM', sort_order = 13
WHERE id = 19 AND name = '成本看板' AND menu_type = 'SETTING';

-- 管理员分配成本看板菜单
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r, sys_menu m WHERE r.code = 'admin' AND m.id = 19;

-- 普通用户分配成本看板菜单（页面只读：本机全部会话的用量汇总）
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r, sys_menu m WHERE r.code = 'user' AND m.id = 19;

-- ============================================================
-- 技能导入导出：Agent Skills 开放标准字段（老库兼容）
-- 背景：license / compatibility / metadata 已并入上面 skill 表的 CREATE 定义，
--      但 CREATE TABLE IF NOT EXISTS 对已存在的表不生效 —— 老库升级后这 3 列并不存在。
--      而 SkillMapper.COLS 是显式列清单（SELECT/INSERT/UPDATE 全用它），
--      缺列会让技能列表、编辑、加载全线报 Column "LICENSE" not found。
-- 说明：H2 支持 IF NOT EXISTS；MySQL/MariaDB 不支持时由 continue-on-error 容忍，
--      下一句不带 IF NOT EXISTS 的写法作为 MySQL 兜底（列已存在时同样被容忍）。
-- ============================================================
ALTER TABLE skill ADD COLUMN IF NOT EXISTS license VARCHAR(100);
ALTER TABLE skill ADD COLUMN license VARCHAR(100);
ALTER TABLE skill ADD COLUMN IF NOT EXISTS compatibility VARCHAR(500);
ALTER TABLE skill ADD COLUMN compatibility VARCHAR(500);
ALTER TABLE skill ADD COLUMN IF NOT EXISTS metadata TEXT;
ALTER TABLE skill ADD COLUMN metadata TEXT;

-- ============================================================
-- 技能描述列扩容（VARCHAR(500) → VARCHAR(1024)）
-- 背景：Agent Skills 标准对 description 的上限是 1024 字符，导出按标准写满；
--      但导入侧此前受列宽限制只能截到 500 —— 一个 800 字的描述「导出再导入」
--      回来就少一半内容。扩到 1024 后导入不再砍，导出 / 导入 / 标准三方一致。
-- 说明：H2 语法可重复执行；MySQL 兜底句在 H2 下报语法错误，
--      由 spring.sql.init.continue-on-error=true 容忍，不影响启动。
-- ============================================================
ALTER TABLE skill ALTER COLUMN description SET DATA TYPE VARCHAR(1024);
-- MySQL/MariaDB 语法兜底（H2 下该句报语法错误但被 continue-on-error 容忍，不影响启动）
ALTER TABLE skill MODIFY COLUMN description VARCHAR(1024) NOT NULL;

-- 2026-12-05：内联 INDEX/KEY 移出 CREATE TABLE（H2 不支持该 MySQL 语法，全新安装会全表建失败）
CREATE INDEX IF NOT EXISTS idx_user_id ON conversation (user_id);
CREATE INDEX IF NOT EXISTS idx_agent_type ON conversation (agent_type);
CREATE INDEX IF NOT EXISTS idx_agent_config_id ON conversation (agent_config_id);
CREATE INDEX IF NOT EXISTS idx_conversation_id ON conversation_message (conversation_id);
CREATE INDEX IF NOT EXISTS idx_created_at ON conversation_message (created_at);
CREATE INDEX IF NOT EXISTS idx_compaction_cid ON conversation_compaction (conversation_id);
CREATE INDEX IF NOT EXISTS idx_start_message ON conversation_compaction (start_message_id);
CREATE INDEX IF NOT EXISTS idx_end_message ON conversation_compaction (end_message_id);
CREATE INDEX IF NOT EXISTS idx_superseded ON conversation_compaction (superseded);
CREATE INDEX IF NOT EXISTS idx_username ON sys_user (username);
CREATE INDEX IF NOT EXISTS idx_parent_conversation_id ON sub_agent_log (parent_conversation_id);
CREATE INDEX IF NOT EXISTS idx_parent_turn_id ON sub_agent_log (parent_turn_id);
CREATE INDEX IF NOT EXISTS idx_agent_id ON sub_agent_log (agent_id);
CREATE INDEX IF NOT EXISTS idx_status ON sub_agent_log (status);
CREATE INDEX IF NOT EXISTS idx_parent_id ON sys_menu (parent_id);
CREATE INDEX IF NOT EXISTS idx_sort ON sys_menu (sort_order);
CREATE INDEX IF NOT EXISTS idx_config_key ON sys_config (config_key);
CREATE INDEX IF NOT EXISTS idx_task_status ON schedule_task (status);
CREATE INDEX IF NOT EXISTS idx_task_agent_type ON schedule_task (agent_type);
CREATE INDEX IF NOT EXISTS idx_task_user_id ON schedule_task (user_id);
CREATE INDEX IF NOT EXISTS idx_provider_code ON llm_provider (code);
CREATE INDEX IF NOT EXISTS idx_provider_enabled ON llm_provider (enabled);
CREATE INDEX IF NOT EXISTS idx_mcp_server_enabled ON mcp_server (enabled);
CREATE INDEX IF NOT EXISTS idx_paa_peer_dir ON p2p_agent_authorization (peer_id, direction);
CREATE INDEX IF NOT EXISTS idx_paa_peer_agent ON p2p_agent_authorization (peer_id, agent_config_id);
CREATE INDEX IF NOT EXISTS idx_pac_peer_agent ON p2p_agent_conversation (peer_id, agent_config_id);
CREATE INDEX IF NOT EXISTS idx_pac_conv ON p2p_agent_conversation (conversation_id);
CREATE INDEX IF NOT EXISTS idx_db_connection_user ON db_connection (user_id);
CREATE INDEX IF NOT EXISTS idx_usage_conversation ON llm_token_usage (conversation_id);
CREATE INDEX IF NOT EXISTS idx_usage_turn ON llm_token_usage (conversation_id, turn_id);
CREATE INDEX IF NOT EXISTS idx_usage_created_at ON llm_token_usage (created_at);
CREATE INDEX IF NOT EXISTS idx_usage_model ON llm_token_usage (model);

-- ============================================================
-- 2026-12-06：补三处查询热点的索引（全量审查发现）
-- ============================================================
-- ① 按轮查询/删除（selectByTurnIdAndMessageType / selectFirstIdByTurnId / 重新生成的按轮裁剪）
--    走的是 conversation_id + turn_id 组合，只有 conversation_id 单列索引时 turn_id 仍需回表过滤。
--    复合索引的前缀已覆盖 conversation_id，原单列索引保留（老库迁移成本低，写放大可忽略）。
CREATE INDEX IF NOT EXISTS idx_conversation_turn ON conversation_message (conversation_id, turn_id);
-- ② 云端文件清单比对：SELECT ... WHERE provider_code = ? AND file_id IS NOT NULL ORDER BY id
--    目前只有 file_id / status / storage_type 三个单列索引，provider_code 每次全表扫。
CREATE INDEX IF NOT EXISTS idx_file_asset_provider ON file_asset (provider_code);
-- ③ 定时任务扫描（每 30 秒一次）：WHERE status='ENABLED' AND execute_time <= NOW() ORDER BY execute_time
--    只有 status 单列索引，排序阶段要额外 sort；execute_time 建索引后可顺带消除排序。
CREATE INDEX IF NOT EXISTS idx_task_execute_time ON schedule_task (execute_time);

-- ============================================================
-- 2026-12-08：跨智能体委托记录（agent_invoke 历史回看）
--   之前调用记录只存在内存注册表（30 分钟 TTL），进程重启/会话切走就查不到；
--   本表持久化「哪一轮、谁委托了谁、B 的会话是哪个、本次产出的消息边界在哪」。
-- ============================================================
CREATE TABLE IF NOT EXISTS agent_invoke_log (
  id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键',
  call_id VARCHAR(64) NOT NULL COMMENT '调用ID（agent_invoke 返回的 callId）',
  caller_conversation_id BIGINT NOT NULL COMMENT '发起方 A 的会话ID',
  caller_turn_id VARCHAR(50) COMMENT '发起该委托的轮次ID，用于消息级固定入口',
  caller_agent_config_id BIGINT COMMENT '发起方 A 的智能体ID',
  target_agent_config_id BIGINT COMMENT '目标智能体 B 的配置ID',
  target_kind VARCHAR(20) DEFAULT 'AGENT' COMMENT '目标类型：AGENT / ACP_AGENT（2026-12-17 二期）',
  target_acp_config_id BIGINT COMMENT '目标外部 ACP 配置ID（target_kind=ACP_AGENT 时）',
  target_agent_name VARCHAR(200) COMMENT '目标智能体名称（列表展示用）',
  target_session_id BIGINT COMMENT 'B 的会话ID（查看聊天记录的入口）',
  baseline_message_id BIGINT COMMENT '本次委托开始前的最后一条消息ID（用于截取本次产出）',
  mode VARCHAR(20) COMMENT 'create_session / continue_session',
  status VARCHAR(20) NOT NULL DEFAULT 'INVOKED' COMMENT 'INVOKED / RUNNING / PENDING / COMPLETED / FAILED / CANCELLED / TIMEOUT',
  error_message TEXT COMMENT '失败原因',
  elapsed_sec INT DEFAULT 0 COMMENT '耗时（秒）',
  created_at DATETIME NOT NULL COMMENT '创建时间',
  updated_at DATETIME NOT NULL COMMENT '更新时间'
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_agent_invoke_log_call ON agent_invoke_log (call_id);
CREATE INDEX IF NOT EXISTS idx_agent_invoke_log_conv ON agent_invoke_log (caller_conversation_id);
CREATE INDEX IF NOT EXISTS idx_agent_invoke_log_turn ON agent_invoke_log (caller_turn_id);

-- ============================================================
-- 批次 18：启动期 DDL 归并（原先散落在 Java 代码 / P2P Mapper XML 里的建表与补列）
-- 说明：与上方 CREATE 定义语义一一对应；新库列已存在时由 IF NOT EXISTS 容忍，
--       老库靠这些 ALTER 补齐。继续沿用「H2 语句 + MySQL 兜底句」写法（失败句由
--       spring.sql.init.continue-on-error=true 容忍）。
-- 维护约定（新增列时同步两处）：CREATE TABLE 定义 + 本段对应的 ALTER 迁移。
-- ============================================================

-- ---- conversation ----
ALTER TABLE conversation ADD COLUMN IF NOT EXISTS user_id BIGINT;
ALTER TABLE conversation ADD COLUMN user_id BIGINT;
ALTER TABLE conversation ADD COLUMN IF NOT EXISTS agent_type VARCHAR(50) DEFAULT 'ai_assistant';
ALTER TABLE conversation ADD COLUMN agent_type VARCHAR(50) DEFAULT 'ai_assistant';
ALTER TABLE conversation ADD COLUMN IF NOT EXISTS agent_config_id BIGINT;
ALTER TABLE conversation ADD COLUMN agent_config_id BIGINT;
ALTER TABLE conversation ADD COLUMN IF NOT EXISTS work_dir VARCHAR(500);
ALTER TABLE conversation ADD COLUMN work_dir VARCHAR(500);
UPDATE conversation SET agent_type = 'ai_assistant' WHERE agent_type IS NULL;

-- ---- conversation_message（content/reasoning 升 LONGTEXT + tool_calls 列；其余列见上文）----
ALTER TABLE conversation_message ALTER COLUMN content SET DATA TYPE LONGTEXT;
ALTER TABLE conversation_message MODIFY COLUMN content LONGTEXT;
ALTER TABLE conversation_message ALTER COLUMN reasoning SET DATA TYPE LONGTEXT;
ALTER TABLE conversation_message MODIFY COLUMN reasoning LONGTEXT;
ALTER TABLE conversation_message ADD COLUMN IF NOT EXISTS tool_calls LONGTEXT;
ALTER TABLE conversation_message ADD COLUMN tool_calls LONGTEXT;

-- 中断残留消息补标（幂等：只改 message_type 为空的行）
UPDATE conversation_message SET message_type = 'interrupted_partial'
WHERE message_type IS NULL AND LOWER(role) = 'assistant'
  AND content LIKE '%⚠️ [回答被中断，以上为已生成的部分]%';

-- 桌面截图注入消息回填（幂等：只回填 message_type 为空的行）
UPDATE conversation_message SET message_type = 'desktop_inject'
WHERE message_type IS NULL AND LOWER(role) = 'user' AND turn_id IS NULL
  AND content LIKE '[系统] 桌面截图已由工具自动注入（screen_capture）%';

-- ---- agent_config ----
ALTER TABLE agent_config ADD COLUMN IF NOT EXISTS temperature DOUBLE DEFAULT 0.3;
ALTER TABLE agent_config ADD COLUMN temperature DOUBLE DEFAULT 0.3;
ALTER TABLE agent_config ADD COLUMN IF NOT EXISTS provider_id BIGINT DEFAULT 1;
ALTER TABLE agent_config ADD COLUMN provider_id BIGINT DEFAULT 1;
ALTER TABLE agent_config ADD COLUMN IF NOT EXISTS provider_code VARCHAR(30);
ALTER TABLE agent_config ADD COLUMN provider_code VARCHAR(30);
ALTER TABLE agent_config ADD COLUMN IF NOT EXISTS character_profile TEXT;
ALTER TABLE agent_config ADD COLUMN character_profile TEXT;

-- 默认 Agent 兜底（极老库上方 INSERT 可能因缺列失败，补列后再执行一次；已存在则被 continue-on-error 忽略）
INSERT INTO agent_config (id, name, description, avatar, system_prompt, tool_names, model_name, thinking_mode, execution_mode, temperature, work_dir, sort_order, enabled, is_default, is_builtin, provider_id, provider_code, character_profile, created_at, updated_at)
VALUES (1, 'AI 助手', '默认的AI编程助手，拥有全部工具', '🤖', NULL, NULL, 'deepseek-v4-flash', 'non-thinking', 'manual', 0.3, NULL, 1, 1, 1, 1, 1, NULL, NULL, NOW(), NOW());

-- 旧名称迁移（幂等，原先由 DeepSeekServiceImpl.afterPropertiesSet 执行）
UPDATE sys_menu SET name = 'AI 助手' WHERE id = 4 AND name = '编码助手';
UPDATE agent_config SET name = 'AI 助手' WHERE id = 1 AND is_builtin = 1 AND name = '编码助手';

-- ---- llm_provider ----
ALTER TABLE llm_provider ADD COLUMN IF NOT EXISTS extra_config TEXT;
ALTER TABLE llm_provider ADD COLUMN extra_config TEXT;

-- ---- skill ----
ALTER TABLE skill ADD COLUMN IF NOT EXISTS agent_config_id BIGINT;
ALTER TABLE skill ADD COLUMN agent_config_id BIGINT;

-- ---- agent_task ----
ALTER TABLE agent_task ALTER COLUMN conversation_id SET NULL;
ALTER TABLE agent_task MODIFY conversation_id BIGINT NULL;
ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS pending_question_uuid VARCHAR(36);
ALTER TABLE agent_task ADD COLUMN pending_question_uuid VARCHAR(36);
ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS pending_question_text TEXT;
ALTER TABLE agent_task ADD COLUMN pending_question_text TEXT;
ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS agent_config_id BIGINT;
ALTER TABLE agent_task ADD COLUMN agent_config_id BIGINT;
ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS task_no VARCHAR(32);
ALTER TABLE agent_task ADD COLUMN task_no VARCHAR(32);
ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS input TEXT;
ALTER TABLE agent_task ADD COLUMN input TEXT;
ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS result TEXT;
ALTER TABLE agent_task ADD COLUMN result TEXT;
ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS progress INT DEFAULT 0;
ALTER TABLE agent_task ADD COLUMN progress INT DEFAULT 0;
ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS work_dir VARCHAR(500);
ALTER TABLE agent_task ADD COLUMN work_dir VARCHAR(500);
ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS priority INT DEFAULT 5;
ALTER TABLE agent_task ADD COLUMN priority INT DEFAULT 5;
ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS retry_count INT DEFAULT 0;
ALTER TABLE agent_task ADD COLUMN retry_count INT DEFAULT 0;
ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS max_retry INT DEFAULT 2;
ALTER TABLE agent_task ADD COLUMN max_retry INT DEFAULT 2;
ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS started_at DATETIME;
ALTER TABLE agent_task ADD COLUMN started_at DATETIME;
ALTER TABLE agent_task ADD COLUMN IF NOT EXISTS finished_at DATETIME;
ALTER TABLE agent_task ADD COLUMN finished_at DATETIME;
CREATE INDEX IF NOT EXISTS idx_agent_task_agent_status ON agent_task(agent_config_id, status);

-- ---- schedule_task ----
ALTER TABLE schedule_task ADD COLUMN IF NOT EXISTS agent_config_id BIGINT;
ALTER TABLE schedule_task ADD COLUMN agent_config_id BIGINT;
ALTER TABLE schedule_task ADD COLUMN IF NOT EXISTS reuse_conversation BOOLEAN DEFAULT FALSE;
ALTER TABLE schedule_task ADD COLUMN reuse_conversation BOOLEAN DEFAULT FALSE;
ALTER TABLE schedule_task ADD COLUMN IF NOT EXISTS permission_level VARCHAR(20) DEFAULT 'workspace';
ALTER TABLE schedule_task ADD COLUMN permission_level VARCHAR(20) DEFAULT 'workspace';
ALTER TABLE schedule_task ADD COLUMN IF NOT EXISTS max_iterations INT DEFAULT 100;
ALTER TABLE schedule_task ADD COLUMN max_iterations INT DEFAULT 100;

-- ---- p2p_agent_authorization ----
ALTER TABLE p2p_agent_authorization ALTER COLUMN agent_avatar SET DATA TYPE VARCHAR(255);
ALTER TABLE p2p_agent_authorization MODIFY COLUMN agent_avatar VARCHAR(255);
ALTER TABLE p2p_agent_authorization ADD COLUMN IF NOT EXISTS agent_name VARCHAR(100) DEFAULT '';
ALTER TABLE p2p_agent_authorization ADD COLUMN agent_name VARCHAR(100) DEFAULT '';
ALTER TABLE p2p_agent_authorization ADD COLUMN IF NOT EXISTS agent_description VARCHAR(500) DEFAULT '';
ALTER TABLE p2p_agent_authorization ADD COLUMN agent_description VARCHAR(500) DEFAULT '';
ALTER TABLE p2p_agent_authorization ADD COLUMN IF NOT EXISTS user_id BIGINT DEFAULT NULL;
ALTER TABLE p2p_agent_authorization ADD COLUMN user_id BIGINT DEFAULT NULL;

-- ---- p2p_chat_message ----
ALTER TABLE p2p_chat_message ADD COLUMN IF NOT EXISTS message_type VARCHAR(20) DEFAULT 'chat';
ALTER TABLE p2p_chat_message ADD COLUMN message_type VARCHAR(20) DEFAULT 'chat';
ALTER TABLE p2p_chat_message ADD COLUMN IF NOT EXISTS agent_config_id BIGINT DEFAULT NULL;
ALTER TABLE p2p_chat_message ADD COLUMN agent_config_id BIGINT DEFAULT NULL;
ALTER TABLE p2p_chat_message ADD COLUMN IF NOT EXISTS agent_name VARCHAR(100) DEFAULT NULL;
ALTER TABLE p2p_chat_message ADD COLUMN agent_name VARCHAR(100) DEFAULT NULL;
ALTER TABLE p2p_chat_message ADD COLUMN IF NOT EXISTS file_name VARCHAR(255) DEFAULT NULL;
ALTER TABLE p2p_chat_message ADD COLUMN file_name VARCHAR(255) DEFAULT NULL;
ALTER TABLE p2p_chat_message ADD COLUMN IF NOT EXISTS file_size BIGINT DEFAULT NULL;
ALTER TABLE p2p_chat_message ADD COLUMN file_size BIGINT DEFAULT NULL;
ALTER TABLE p2p_chat_message ADD COLUMN IF NOT EXISTS mime_type VARCHAR(100) DEFAULT NULL;
ALTER TABLE p2p_chat_message ADD COLUMN mime_type VARCHAR(100) DEFAULT NULL;
ALTER TABLE p2p_chat_message ADD COLUMN IF NOT EXISTS file_category VARCHAR(20) DEFAULT NULL;
ALTER TABLE p2p_chat_message ADD COLUMN file_category VARCHAR(20) DEFAULT NULL;
ALTER TABLE p2p_chat_message ADD COLUMN IF NOT EXISTS transfer_id VARCHAR(36) DEFAULT NULL;
ALTER TABLE p2p_chat_message ADD COLUMN transfer_id VARCHAR(36) DEFAULT NULL;
ALTER TABLE p2p_chat_message ADD COLUMN IF NOT EXISTS file_status VARCHAR(20) DEFAULT NULL;
ALTER TABLE p2p_chat_message ADD COLUMN file_status VARCHAR(20) DEFAULT NULL;
ALTER TABLE p2p_chat_message ADD COLUMN IF NOT EXISTS local_path VARCHAR(500) DEFAULT NULL;
ALTER TABLE p2p_chat_message ADD COLUMN local_path VARCHAR(500) DEFAULT NULL;

-- ---- p2p_known_peer ----
ALTER TABLE p2p_known_peer ADD COLUMN IF NOT EXISTS public_key TEXT;
ALTER TABLE p2p_known_peer ADD COLUMN public_key TEXT;
ALTER TABLE p2p_known_peer ADD COLUMN IF NOT EXISTS trusted INT DEFAULT 0;
ALTER TABLE p2p_known_peer ADD COLUMN trusted INT DEFAULT 0;
ALTER TABLE p2p_known_peer ADD COLUMN IF NOT EXISTS permissions VARCHAR(100) DEFAULT 'chat,file,agent';
ALTER TABLE p2p_known_peer ADD COLUMN permissions VARCHAR(100) DEFAULT 'chat,file,agent';

-- ---- agent_invoke_log（ACP 二期：外部 ACP Agent 也作为委托目标，复用同一张调用记录表）----
ALTER TABLE agent_invoke_log ADD COLUMN IF NOT EXISTS target_kind VARCHAR(20) DEFAULT 'AGENT';
ALTER TABLE agent_invoke_log ADD COLUMN target_kind VARCHAR(20) DEFAULT 'AGENT';
ALTER TABLE agent_invoke_log ADD COLUMN IF NOT EXISTS target_acp_config_id BIGINT;
ALTER TABLE agent_invoke_log ADD COLUMN target_acp_config_id BIGINT;
UPDATE agent_invoke_log SET target_kind = 'AGENT' WHERE target_kind IS NULL;

-- ============================================================
-- 2026-12-17：工具结果原文表（统一截断的原文存档，供 read_tool_result 分页读取）
--   上下文里只放截断后的内容（去尾 + 剩余字符数提示），被截断的工具结果原文整份存这里。
--   查询键是 (conversation_id, tool_call_id)：截断标记里的 result_id 就是 tool_call_id。
-- ============================================================
CREATE TABLE IF NOT EXISTS tool_result_raw (
  id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键',
  conversation_id BIGINT NOT NULL COMMENT '会话ID',
  tool_call_id VARCHAR(64) NOT NULL COMMENT '工具调用ID（截断提示里的引用号 result_id）',
  tool_name VARCHAR(64) COMMENT '工具名',
  content LONGTEXT NOT NULL COMMENT '工具结果原文（未截断，不进入上下文）',
  total_chars INT NOT NULL DEFAULT 0 COMMENT '原文字符数',
  created_at DATETIME NOT NULL COMMENT '创建时间',
  FOREIGN KEY (conversation_id) REFERENCES conversation(id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS idx_tool_result_raw_conv_tc ON tool_result_raw (conversation_id, tool_call_id);

-- ============================================================
-- 2026-12-17：ACP 双向接入（一期：方向 A 会话记录 + ACP 管理菜单）
--   约定：H2 写法在前、MySQL/MariaDB 兜底句在后（失败句由 spring.sql.init.continue-on-error 容忍）
--   ⚠️ 不写内联 INDEX/KEY（H2 不支持该 MySQL 语法）；索引一律 CREATE INDEX IF NOT EXISTS 单句
--   ⚠️ 菜单 id：17/18 已被「数据库连接 / 文件管理」占用 → 本表用 20；
--      menu_type 必须为 AI（写 SETTING 在既有 Layout 分组下不可见，见本文件 L805 注释的教训）
--   ⚠️ conversation_id 故意不建外键：会话被清理时记录要保留（会话记录是审计视图，
--      不随会话删除消失）；清理顺序由 reset-data / 保留期裁剪显式控制。
-- ============================================================
CREATE TABLE IF NOT EXISTS acp_session_record (
  id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键',
  session_key VARCHAR(64) NOT NULL COMMENT 'ACP 会话标识（session/new 返回的 sessionId）',
  client_name VARCHAR(100) COMMENT '客户端名称（握手 clientInfo.name）',
  client_version VARCHAR(50) COMMENT '客户端版本',
  protocol_version VARCHAR(20) COMMENT '协商的协议版本',
  work_dir VARCHAR(500) COMMENT '客户端传入的工作目录',
  message_count INT DEFAULT 0 COMMENT '消息条数（提示数 + 助手回合数）',
  tool_call_count INT DEFAULT 0 COMMENT '工具调用次数',
  result_status VARCHAR(20) DEFAULT 'RUNNING' COMMENT 'RUNNING / COMPLETED / DISCONNECTED / FAILED / CANCELLED',
  result_reason VARCHAR(500) COMMENT '结果原因（人话；不落提示词全文与工具输出原文）',
  conversation_id BIGINT COMMENT '内部会话 ID（agent_type=acp_session）',
  started_at DATETIME NOT NULL COMMENT '开始时间',
  ended_at DATETIME COMMENT '结束时间'
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_acp_session_key ON acp_session_record (session_key);
CREATE INDEX IF NOT EXISTS idx_acp_session_started ON acp_session_record (started_at);

-- 新增 AI 菜单：ACP 管理（仅管理员）。排序取 6：AI 组 1~5 已被
-- 智能体(11)/技能(12)/MCP 服务器(15)/定时任务(9)/踩坑经验(16) 占满，新项排在「踩坑经验」之后。
INSERT INTO sys_menu (id, name, path, icon, parent_id, sort_order, menu_type) VALUES
(20, 'ACP 管理', '/acp', 'LinkOutlined', NULL, 6, 'AI');

-- 老库迁移兜底（照 id=19 的同形写法）：早期若被写成 SETTING，这里改回 AI（只在名字对得上时改，
-- 避免 id 被复用时误伤；重复执行无副作用）
UPDATE sys_menu SET menu_type = 'AI', sort_order = 6
WHERE id = 20 AND name = 'ACP 管理' AND menu_type <> 'AI';

-- 管理员分配 ACP 管理菜单
INSERT INTO sys_role_menu (role_id, menu_id)
SELECT r.id, m.id FROM sys_role r, sys_menu m WHERE r.code = 'admin' AND m.id = 20;

-- ============================================================
-- 2026-12-17：ACP 双向接入（二期：方向 B —— 外部 ACP Agent 配置）
--   约定：H2 写法在前、MySQL/MariaDB 兑底句在后（失败句由 spring.sql.init.continue-on-error 容忍）
--   敏感值：env 列永不复显（VO 只给 hasEnv / envCount / secretCount / envKeys），更新时 null 保住原值
-- ============================================================
CREATE TABLE IF NOT EXISTS acp_agent_config (
  id BIGINT AUTO_INCREMENT PRIMARY KEY COMMENT '主键',
  name VARCHAR(100) NOT NULL COMMENT '名称（全局唯一）',
  description TEXT COMMENT '说明',
  command VARCHAR(500) NOT NULL COMMENT '启动命令（绝对路径或 PATH 上的可执行名，不经 shell）',
  args TEXT COMMENT '参数（JSON 数组，不做 shell 展开）',
  env TEXT COMMENT '环境变量（JSON 数组 [{key,value,secret}]；value 永不复显/不打日志）',
  work_dir VARCHAR(500) NOT NULL COMMENT '工作目录（必需、保存时须存在）',
  permission_level VARCHAR(20) DEFAULT 'MANUAL' COMMENT '权限档位：MANUAL / AUTO',
  connect_timeout_sec INT DEFAULT 30 COMMENT '连接超时（秒，5~300）',
  task_timeout_sec INT DEFAULT 600 COMMENT '单任务超时（秒，30~3600）',
  enabled BOOLEAN DEFAULT 0 COMMENT '是否启用',
  auto_connect BOOLEAN DEFAULT 1 COMMENT '应用启动时是否自动连接（失败不阻塞启动）',
  last_status VARCHAR(20) DEFAULT 'DISABLED' COMMENT '上次运行态（展示用）：DISABLED / IDLE / FAILED',
  last_child_pid BIGINT DEFAULT NULL COMMENT '最近一次拉起的子进程 PID（孤儿清理用）',
  created_at DATETIME NOT NULL COMMENT '创建时间',
  updated_at DATETIME NOT NULL COMMENT '更新时间'
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_acp_agent_name ON acp_agent_config (name);
CREATE INDEX IF NOT EXISTS idx_acp_agent_enabled ON acp_agent_config (enabled);
