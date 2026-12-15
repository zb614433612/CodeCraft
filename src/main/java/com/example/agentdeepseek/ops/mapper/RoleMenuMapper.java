package com.example.agentdeepseek.ops.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * 角色-菜单关联数据访问接口。
 *
 * <p>SQL 全部在 {@code resources/mapper/ops/RoleMenuMapper.xml}（批次 11b 从注解外置）。</p>
 */
@Mapper
@Repository
public interface RoleMenuMapper {

    List<Long> selectMenuIdsByRoleId(@Param("roleId") Long roleId);

    int insert(@Param("roleId") Long roleId, @Param("menuId") Long menuId);

    int deleteByRoleId(@Param("roleId") Long roleId);

    int deleteByMenuId(@Param("menuId") Long menuId);
}
