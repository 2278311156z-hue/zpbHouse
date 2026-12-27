package io.zpb.house;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AccountUpdateTest {
    @Test
    void invalidRecipientRollsBackProfileAndTicketRevision(@TempDir Path root) throws Exception {
        var db = new Db(root.toString());
        new HouseStore(db);
        var accounts = new Accounts(db);
        var admin = accounts.create(new Accounts.Form("管理员", "13900000001", true, true, "123456", null), true);
        var staff = accounts.create(new Accounts.Form("员工", "13900000002", false, true, null, null), false);

        var disabled = new Accounts.Form("已离职", "13900000003", false, false, null, 999L);
        var error = assertThrows(ApiError.class, () -> accounts.update(admin, staff.id(), disabled));
        assertEquals(400, error.http());
        var unchanged = accounts.resolve(staff);
        assertNotNull(unchanged);
        assertEquals("员工", unchanged.name());
        assertEquals("13900000002", unchanged.phone());
    }

    @Test
    void staleAdminCannotWriteAfterEditingOwnProfile(@TempDir Path root) throws Exception {
        var accounts = new Accounts(new Db(root.toString()));
        var admin = accounts.create(new Accounts.Form("管理员", "13900000001", true, true, "123456", null), true);
        var staff = accounts.create(new Accounts.Form("员工", "13900000002", false, true, null, null), false);
        var renamed = new Accounts.Form("新名称", "13900000001", true, true, null, null);
        accounts.update(admin, admin.id(), renamed);
        assertNull(accounts.resolve(admin));

        var profile = new Accounts.Form("同事", "13900000002", false, true, null, null);
        var error = assertThrows(ApiError.class, () -> accounts.update(admin, staff.id(), profile));
        assertEquals(403, error.http());
        assertEquals("员工", accounts.resolve(staff).name());

        var renewed = new Accounts.Ticket(admin.id(), admin.revision() + 1);
        accounts.update(renewed, staff.id(), profile);
        assertNull(accounts.resolve(staff));
    }
}
