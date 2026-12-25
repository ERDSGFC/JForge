package io.github.erdsgfc.postgresql.entity;

import io.github.erdsgfc.jforge.annotation.Column;
import io.github.erdsgfc.jforge.annotation.Id;
import io.github.erdsgfc.jforge.annotation.WritePolicy;

public interface SysRole extends BaseEntity {

    @Id
    long roleId();
    SysRole roleId(long roleId);

    String roleName();
    SysRole roleName(String roleName);

    byte roleStatus();
    SysRole roleStatus(byte roleStatus);

    @Column(name = "remark", write = WritePolicy.BOTH)
    default String remark() {
        return "";
    }
    SysRole remark(String remark);
}
