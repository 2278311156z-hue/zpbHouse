package io.zpb.house;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.zpb.house.dao.Db;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.AccountModels;
import io.zpb.house.service.AccountService;
import io.zpb.house.service.HouseService;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AccountUpdateTest {
    @Test
    void invalidRecipientRollsBackProfileAndTicketRevision(@TempDir Path root) throws Exception {
        var db = new Db(root.toString());
        new HouseService(db);
        var accounts = new AccountService(db);
        var admin = accounts.create(new AccountModels.Form("管理员", "13900000001", true, true, "123456", null), true);
        var staff = accounts.create(new AccountModels.Form("员工", "13900000002", false, true, null, null), false);

        var disabled = new AccountModels.Form("已离职", "13900000003", false, false, null, 999L);
        var error = assertThrows(ApiError.class, () -> accounts.update(admin, staff.id(), disabled));
        assertEquals(400, error.http());
        var unchanged = accounts.resolve(staff);
        assertNotNull(unchanged);
        assertEquals("员工", unchanged.name());
        assertEquals("13900000002", unchanged.phone());
    }

    @Test
    void staleAdminCannotWriteAfterEditingOwnProfile(@TempDir Path root) throws Exception {
        var accounts = new AccountService(new Db(root.toString()));
        var admin = accounts.create(new AccountModels.Form("管理员", "13900000001", true, true, "123456", null), true);
        var staff = accounts.create(new AccountModels.Form("员工", "13900000002", false, true, null, null), false);
        var renamed = new AccountModels.Form("新名称", "13900000001", true, true, null, null);
        accounts.update(admin, admin.id(), renamed);
        assertNull(accounts.resolve(admin));

        var profile = new AccountModels.Form("同事", "13900000002", false, true, null, null);
        var error = assertThrows(ApiError.class, () -> accounts.update(admin, staff.id(), profile));
        assertEquals(403, error.http());
        assertEquals("员工", accounts.resolve(staff).name());

        var renewed = new AccountModels.Ticket(admin.id(), admin.revision() + 1);
        accounts.update(renewed, staff.id(), profile);
        assertNull(accounts.resolve(staff));
    }
}
