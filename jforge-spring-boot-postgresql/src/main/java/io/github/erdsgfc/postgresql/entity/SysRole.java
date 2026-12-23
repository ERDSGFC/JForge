package io.github.erdsgfc.postgresql.entity;

import io.github.erdsgfc.jforge.annotation.Id;

public interface SysRole {

    @Id
    long id();

    String name();
}
