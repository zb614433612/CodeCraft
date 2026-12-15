package com.example.agentdeepseek.ops.mapper;

import com.example.agentdeepseek.ops.model.entity.User;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 用户数据访问接口。
 *
 * <p>SQL 全部在 {@code resources/mapper/ops/UserMapper.xml}（批次 11b 从注解外置）。</p>
 */
@Mapper
@Repository
public interface UserMapper {

    /**
     * 建表探测：仅验证连接可用。
     */
    int createTable();

    /**
     * 插入新用户。
     *
     * @param user 用户实体
     * @return 受影响的行数
     */
    int insert(User user);

    /**
     * 根据 ID 查询用户。
     *
     * @param id 用户 ID
     * @return 用户实体
     */
    Optional<User> selectById(@Param("id") Long id);

    /**
     * 根据用户名查询用户。
     *
     * @param username 用户名
     * @return 用户实体
     */
    Optional<User> selectByUsername(@Param("username") String username);

    /**
     * 分页查询所有用户。
     *
     * @param offset 偏移量
     * @param limit  每页条数
     * @return 用户列表
     */
    List<User> selectAll(@Param("offset") int offset, @Param("limit") int limit);

    /**
     * 查询用户总数。
     *
     * @return 用户总数
     */
    long selectCount();

    /**
     * 更新用户信息（密码、昵称、角色、邮箱、手机号、头像、状态、更新时间）。
     *
     * @param user 用户实体
     * @return 受影响的行数
     */
    int update(User user);

    /**
     * 删除用户。
     *
     * @param id 用户 ID
     * @return 受影响的行数
     */
    int delete(@Param("id") Long id);

    /**
     * 按用户名模糊搜索（分页）。
     *
     * @param username 搜索关键词
     * @param offset   偏移量
     * @param limit    每页条数
     * @return 用户列表
     */
    List<User> searchByUsername(@Param("username") String username,
                                @Param("offset") int offset,
                                @Param("limit") int limit);

    /**
     * 按用户名模糊搜索统计总数。
     *
     * @param username 搜索关键词
     * @return 匹配的用户总数
     */
    long countByUsername(@Param("username") String username);
}
