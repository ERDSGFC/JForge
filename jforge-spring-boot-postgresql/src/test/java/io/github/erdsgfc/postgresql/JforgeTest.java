package io.github.erdsgfc.postgresql;

import io.github.erdsgfc.postgresql.entity.SysAdmin;
import io.github.erdsgfc.postgresql.entity.SysRole;
import io.github.erdsgfc.postgresql.repository.SysAdminRepository;
import io.github.erdsgfc.postgresql.repository.SysRoleRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.Rollback;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest
public class JforgeTest {

    @Autowired
    SysAdminRepository sysAdminRepository;

    @Autowired
    SysRoleRepository sysRoleRepository;

    @Test
//    @Transactional
//    @Rollback(false)
    void saveRole() {
        SysRole entity = sysRoleRepository.createEntity();
        entity.roleId(4L).roleName("admin4").roleStatus((byte) 2).remark("remark");
        sysRoleRepository.save(entity);
    }
    @Test
    void findRole() {
        if (sysRoleRepository.count() != 0) {
            sysRoleRepository.findAll().forEach(System.out::println);
        }
    }

//
//    @Test
//    void updateAdminStatus() {
//        long l = sysAdminRepository.updateAdminStatus(1, 2, new long[]{1L, 2L});
//    }
}
