package com.example.agentdeepseek.ops.mapper;

import com.example.agentdeepseek.ops.model.entity.Menu;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * 菜单数据访问接口。
 *
 * <p>SQL 全部在 {@code resources/mapper/ops/MenuMapper.xml}（批次 11b 从注解外置）。</p>
 */
@Mapper
@Repository
public interface MenuMapper {

    List<Menu> selectAll();

    Menu selectById(@Param("id") Long id);

    List<Menu> selectByType(@Param("menuType") String menuType);

    List<Menu> selectByIds(@Param("ids") List<Long> ids);

    int insert(Menu menu);

    int update(Menu menu);

    int delete(@Param("id") Long id);

    List<Long> selectParentIds();
}
