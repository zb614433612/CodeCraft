package com.example.agentdeepseek.ops.service.impl;

import com.example.agentdeepseek.common.response.PageResult;
import com.example.agentdeepseek.filter.TokenAuthenticator;
import com.example.agentdeepseek.ops.mapper.RoleMapper;
import com.example.agentdeepseek.ops.mapper.UserMapper;
import com.example.agentdeepseek.ops.model.dto.LoginRequest;
import com.example.agentdeepseek.ops.model.dto.LoginResponse;
import com.example.agentdeepseek.ops.model.entity.Role;
import com.example.agentdeepseek.ops.model.entity.User;
import com.example.agentdeepseek.ops.service.UserService;
import com.example.agentdeepseek.util.Md5Util;
import com.example.agentdeepseek.util.RandomCodeUtil;
import com.example.agentdeepseek.ops.support.BizException;
import com.example.agentdeepseek.ops.support.ProfileRenamer;
import com.example.agentdeepseek.util.TokenStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 用户服务实现
 */
@Service
@Slf4j
public class UserServiceImpl implements UserService, TokenAuthenticator {

    // token过期时间（秒）
    private static final long TOKEN_EXPIRE_SECONDS = 7200; // 2小时

    private final UserMapper userMapper;
    private final RoleMapper roleMapper;
    private final TokenStore tokenStore;

    /** 个人信息更新（含改名）需显式事务：用户名与昵称/邮箱/头像同批提交，失败整体回滚 */
    private final TransactionTemplate txTemplate;

    public UserServiceImpl(UserMapper userMapper, RoleMapper roleMapper, TokenStore tokenStore,
                           PlatformTransactionManager transactionManager) {
        this.userMapper = userMapper;
        this.roleMapper = roleMapper;
        this.tokenStore = tokenStore;
        this.txTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * 从 sys_role 表获取角色编码，找不到时返回默认值
     */
    private String getRoleCode(String preferCode, String fallback) {
        if (preferCode != null) {
            Role role = roleMapper.selectByCode(preferCode);
            if (role != null) return role.getCode();
        }
        // 取第一个启用的角色作为默认
        List<Role> roles = roleMapper.selectAll();
        if (!roles.isEmpty()) return roles.get(0).getCode();
        return fallback;
    }

    @Override
    public String generateRandomCode(String username) {
        // 生成4位随机码（字母数字）
        String randomCode = RandomCodeUtil.generate(4);
        // 存储到 Redis，1分钟过期
        tokenStore.saveRandomCode(username, randomCode);
        log.info("生成随机码: username={}, randomCode={}", username, randomCode);
        return randomCode;
    }

    @Override
    public LoginResponse login(LoginRequest request) {
        String username = request.getUsername();
        String password = request.getPassword(); // 前端二次加密后的密码：MD5(前端MD5(明文密码) + 随机码)

        // 1. 从 Redis 获取随机码
        String storedRandomCode = tokenStore.getRandomCode(username);
        if (storedRandomCode == null) {
            throw new RuntimeException("随机码无效或已过期");
        }
        // 使用后删除随机码
        tokenStore.deleteRandomCode(username);

        // 2. 查询用户
        User user = userMapper.selectByUsername(username)
                .orElseThrow(() -> new RuntimeException("用户不存在"));

        // 3. 检查用户状态
        if (user.getStatus() != null && user.getStatus() == 0) {
            throw new RuntimeException("该账号已被禁用，请联系管理员");
        }

        // 4. 验证密码
        // 数据库存储的是 MD5(明文密码)
        // 前端传来的password是 MD5(前端MD5(明文密码) + 随机码)
        // 验证：将数据库密码与随机码拼接后MD5加密，与前端传来的password比较
        String expectedPassword = Md5Util.md5(user.getPassword() + storedRandomCode);
        if (!expectedPassword.equals(password)) {
            throw new RuntimeException("密码错误");
        }

        // 5. 生成token
        String token = UUID.randomUUID().toString().replace("-", "");

        // 存储用户信息到 Redis
        Map<String, String> userInfo = new HashMap<>();
        userInfo.put("id", user.getId().toString());
        userInfo.put("username", user.getUsername());
        userInfo.put("nickname", user.getNickname() != null ? user.getNickname() : "");
        userInfo.put("role", user.getRole() != null ? user.getRole() : "user");
        tokenStore.saveToken(token, userInfo);

        log.info("用户登录成功: username={}, userId={}, role={}", username, user.getId(), user.getRole());

        // 6. 返回响应
        LoginResponse response = new LoginResponse();
        response.setUserId(user.getId());
        response.setUsername(user.getUsername());
        response.setNickname(user.getNickname());
        response.setRole(user.getRole() != null ? user.getRole() : "user");
        response.setToken(token);
        response.setExpire(TOKEN_EXPIRE_SECONDS);
        return response;
    }

    @Override
    public Long validateToken(String token) {
        // 检查token是否存在
        if (!tokenStore.hasToken(token)) {
            return null;
        }
        // 从缓存中获取用户ID
        String userIdStr = tokenStore.getTokenField(token, "id");
        if (userIdStr == null) {
            return null;
        }
        // 刷新token过期时间
        tokenStore.refreshToken(token);
        /*
          ⚠️ 必须容错（2026-11-16 修复）。

          此前直接 `return Long.parseLong(userIdStr)`：一旦缓存里的 id 被污染成非数字
          （手工改缓存、旧版本写入格式变化、Redis 数据错乱等），这里会抛 NumberFormatException
          一路冒泡到过滤器/全局异常处理器，导致**每一个带该 token 的请求都 500**，
          且用户无法自行恢复（只能等 token 过期）。按「无效 token 视同未认证」处理更安全：
          返回 null 让调用方走 401 未授权流程，用户重新登录即可。
         */
        try {
            return Long.parseLong(userIdStr.trim());
        } catch (NumberFormatException e) {
            log.warn("token 中的 userId 非法（缓存被污染？），按未认证处理: userId={}", userIdStr);
            return null;
        }
    }

    @Override
    public String getUsernameByToken(String token) {
        return tokenStore.getTokenField(token, "username");
    }

    @Override
    public String getRoleByToken(String token) {
        return tokenStore.getTokenField(token, "role");
    }

    @Override
    public void logout(String token) {
        tokenStore.deleteToken(token);
        /*
          只打印凭证前缀（2026-12-06）。

          <p>token 等同于一份密码。而日志是本产品最常被分享出去的东西 —— 用户排障时会把
          日志截图、粘贴到对话里、甚至直接喂给模型分析，完整凭证就这样跟着流出去了。</p>
         */
        log.info("用户注销: token={}", maskToken(token));
    }

    /** 凭证脱敏：保留前 6 位便于对照，其余只报长度（不泄露任何可还原的信息） */
    private static String maskToken(String token) {
        if (token == null || token.isEmpty()) {
            return "(empty)";
        }
        if (token.length() <= 6) {
            return "***";
        }
        return token.substring(0, 6) + "***(len=" + token.length() + ")";
    }

    @Override
    public void ensureTable() {
        userMapper.createTable();
    }

    // 2026-12-17：已删除 createDefaultAdminIfNotExists（默认凭据清理；初始账号由引导页创建）

    // ========== 用户管理接口实现 ==========

    /** 用户列表默认每页条数（与 Controller 的 defaultValue 保持一致） */
    private static final int DEFAULT_USER_PAGE_SIZE = 10;
    /** 用户列表每页条数上限：防止 pageSize 传成极端值一次拉空整表 */
    private static final int MAX_USER_PAGE_SIZE = 200;

    @Override
    public PageResult<User> listUsers(int page, int pageSize, String search) {
        /*
          ⚠️ offset 必须用 long 计算并做上下限钳制（2026-11-16 修复）。

          此前写 `int offset = (page - 1) * pageSize;`，而 Controller 的 page / pageSize
          都是 @RequestParam 直接取的 int，**没有任何上限校验**。一旦 page 传大值
          （前端翻页 bug、脚本误调、恶意请求），(page-1)*pageSize 在 int 上溢出成负数：
            page=2147483647, pageSize=100 → 溢出为负数
          → `LIMIT -214748..., 100` → 数据库报错或返回不可预期结果。

          修复分两层：
          1) 这里用 long 计算再收敛，pageSize 夹到 [1, MAX_USER_PAGE_SIZE]，page 至少 1；
          2) offset 用 long 中转，超过 Integer.MAX_VALUE 时按「该页已超出数据范围」处理：
             直接把 offset 顶到最大可表达值（查询必然返回空列表，且不会让 SQL 报错）。
             不抛异常是为了保持接口语义稳定 —— 越界页返回空页 + 正确 total 更符合分页契约。
         */
        int safePage = Math.max(page, 1);
        int safeSize = Math.max(1, Math.min(pageSize <= 0 ? DEFAULT_USER_PAGE_SIZE : pageSize, MAX_USER_PAGE_SIZE));
        long offsetLong = (long) (safePage - 1) * safeSize;
        // 越过 int 上限时收敛到 Integer.MAX_VALUE：保证不溢出、SQL 不报错、语义上等价于「空页」
        int offset = (int) Math.min(offsetLong, Integer.MAX_VALUE);

        List<User> users;
        long total;
        if (search != null && !search.trim().isEmpty()) {
            users = userMapper.searchByUsername(search.trim(), offset, safeSize);
            total = userMapper.countByUsername(search.trim());
        } else {
            users = userMapper.selectAll(offset, safeSize);
            total = userMapper.selectCount();
        }
        return new PageResult<>(users, total, page, pageSize);
    }

    @Override
    public User createUser(User user) {
        // 检查用户名是否已存在
        if (userMapper.selectByUsername(user.getUsername()).isPresent()) {
            throw new RuntimeException("用户名已存在");
        }

        // 设置默认值
        if (user.getRole() == null || user.getRole().trim().isEmpty()) {
            user.setRole(getRoleCode(null, "user"));
        }
        if (user.getStatus() == null) {
            user.setStatus(1);
        }
        // 密码MD5加密存储（与登录校验逻辑一致）
        if (user.getPassword() != null && !user.getPassword().trim().isEmpty()) {
            user.setPassword(Md5Util.md5(user.getPassword()));
        }
        user.setCreateTime(LocalDateTime.now());
        user.setUpdateTime(LocalDateTime.now());

        userMapper.insert(user);
        log.info("创建用户: username={}, role={}, id={}", user.getUsername(), user.getRole(), user.getId());
        return user;
    }

    @Override
    public void updateUser(User user) {
        User existing = userMapper.selectById(user.getId())
                .orElseThrow(() -> new RuntimeException("用户不存在"));

        // 继承现有值（防止前端未传字段被覆盖为null）
        if (user.getUsername() == null) user.setUsername(existing.getUsername());
        if (user.getPassword() == null || user.getPassword().trim().isEmpty()) {
            user.setPassword(existing.getPassword());
        } else {
            // 新密码需要MD5加密存储
            user.setPassword(Md5Util.md5(user.getPassword()));
        }
        if (user.getNickname() == null) user.setNickname(existing.getNickname());
        if (user.getRole() == null) user.setRole(existing.getRole());
        if (user.getEmail() == null) user.setEmail(existing.getEmail());
        if (user.getPhone() == null) user.setPhone(existing.getPhone());
        if (user.getAvatar() == null) user.setAvatar(existing.getAvatar());
        if (user.getStatus() == null) user.setStatus(existing.getStatus());

        // 保留原有创建时间
        user.setCreateTime(existing.getCreateTime());
        user.setUpdateTime(LocalDateTime.now());

        userMapper.update(user);
        log.info("更新用户: id={}, username={}, role={}", user.getId(), user.getUsername(), user.getRole());
    }

    @Override
    public void deleteUser(Long id) {
        // 检查用户是否存在
        User user = userMapper.selectById(id)
                .orElseThrow(() -> new RuntimeException("用户不存在"));

        // 保护最后一个管理员不被删除
        if ("admin".equals(user.getRole())) {
            long totalUsers = userMapper.selectCount();
            List<User> allUsers = userMapper.selectAll(0, (int) totalUsers);
            boolean hasOtherAdmin = allUsers.stream()
                    .anyMatch(u -> "admin".equals(u.getRole()) && !u.getId().equals(id));
            if (!hasOtherAdmin) {
                throw new RuntimeException("无法删除最后一个管理员");
            }
        }

        userMapper.delete(id);
        log.info("删除用户: id={}, username={}", id, user.getUsername());
    }

    @Override
    public User getUserById(Long id) {
        return userMapper.selectById(id)
                .orElseThrow(() -> new RuntimeException("用户不存在"));
    }

    @Override
    public User getCurrentUserProfile(Long userId) {
        User user = userMapper.selectById(userId)
                .orElseThrow(() -> new RuntimeException("用户不存在"));
        // 脱敏密码，不返回给前端
        user.setPassword(null);
        return user;
    }

    @Override
    public void updateProfile(Long userId, User user) {
        User existing = userMapper.selectById(userId)
                .orElseThrow(() -> new RuntimeException("用户不存在"));

        // 改名意图只来自 payload 里的 username：字段缺席 / 空白 / 与库一致 → 不改名
        String newUsername = ProfileRenamer.prepareRename(existing, user, userMapper);
        final boolean usernameChanged = newUsername != null;

        if (user.getNickname() != null) {
            existing.setNickname(user.getNickname());
        }
        if (user.getEmail() != null) {
            existing.setEmail(user.getEmail());
        }
        if (user.getPhone() != null) {
            existing.setPhone(user.getPhone());
        }
        if (user.getAvatar() != null) {
            existing.setAvatar(user.getAvatar());
        }
        existing.setUpdateTime(LocalDateTime.now());

        try {   // 昵称/邮箱/手机/头像与用户名同批事务（失败整体回滚）
            txTemplate.executeWithoutResult(status -> {
                userMapper.update(existing);
                if (usernameChanged) {
                    userMapper.updateUsername(userId, newUsername);
                }
            });
        } catch (DuplicateKeyException dup) {
            throw new BizException(40902, "该用户名已被占用");   // DB UNIQUE 兜底（只挡精确同名）
        }

        // 内存副作用不可回滚 → 事务提交之后才能改会话里的 username 副本
        if (usernameChanged) {
            try {
                tokenStore.updateUsername(userId, newUsername);
            } catch (Exception e) {
                log.warn("同步会话中的用户名失败（不影响改名结果）: userId={}, err={}", userId, e.getMessage());
            }
        }
        log.info("更新个人信息: userId={}, usernameChanged={}", userId, usernameChanged);
    }

    @Override
    public void changePassword(Long userId, String oldPassword, String newPassword) {
        User user = userMapper.selectById(userId)
                .orElseThrow(() -> new RuntimeException("用户不存在"));

        // 验证旧密码
        if (!user.getPassword().equals(oldPassword)) {
            throw new RuntimeException("旧密码错误");
        }

        // 更新新密码
        user.setPassword(newPassword);
        user.setUpdateTime(LocalDateTime.now());
        userMapper.update(user);

        // 清除该用户的所有登录 token，强制重新登录
        tokenStore.invalidateUserTokens(userId);
        log.info("用户修改密码并清除所有 token: userId={}", userId);
    }
}
