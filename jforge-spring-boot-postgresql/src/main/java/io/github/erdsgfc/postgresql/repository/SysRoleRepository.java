package io.github.erdsgfc.postgresql.repository;

import io.github.erdsgfc.jforge.annotation.Dao;
import io.github.erdsgfc.jforge.annotation.JForgeConfig;
import io.github.erdsgfc.jforge.core.BaseRepository;
import io.github.erdsgfc.postgresql.entity.SysRole;

@Dao

public interface SysRoleRepository extends BaseRepository<SysRole,Long> {
}
