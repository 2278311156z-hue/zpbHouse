package io.zpb.house.service;

import io.zpb.house.dao.AccountRepository;
import io.zpb.house.dao.Db;
import io.zpb.house.dao.HouseRepository;
import io.zpb.house.exception.ApiError;
import io.zpb.house.model.AccountModels.Form;
import io.zpb.house.model.AccountModels.Person;
import io.zpb.house.model.AccountModels.Ticket;
import io.zpb.house.model.AccountModels.User;
import io.zpb.house.model.Actor;
import io.zpb.house.security.PasswordPolicy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** 只有不可变的 ID 和账号版本进入会话，更名、停用、改密和降级后旧会话立即失效。 */
@Component
public final class AccountService {
    private static final Pattern PHONE = Pattern.compile("1[0-9]{10}");
    private final AccountRepository repository;
    private final PasswordPolicy passwords = new PasswordPolicy();

    public AccountService(Db db) {
        repository = new AccountRepository(db);
    }

    private static String checkName(String value) {
        if (value == null
                || value.isBlank()
                || value.strip().length() > 40
                || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new ApiError(400, "请输入 1～40 个字符的姓名");
        }
        return value.strip();
    }

    private static String checkPhone(String value) {
        if (value == null || !PHONE.matcher(value.strip()).matches()) throw new ApiError(400, "请输入 11 位手机号");
        return value.strip();
    }

    public boolean needsSetup() throws SQLException {
        return repository.needsSetup();
    }

    public Ticket authenticate(String phone, String password) throws SQLException {
        var login = repository.login(checkPhone(phone));
        if (!passwords.matches(password, login == null ? null : login.digest()) || login == null) {
            throw new ApiError(401, "手机号或密码错误");
        }
        // 只有密码验证通过后才告知账号状态。
        if (!login.enabled()) throw new ApiError(401, "账号已停用，请联系管理员");
        return login.ticket();
    }

    public Actor resolve(Ticket ticket) throws SQLException {
        return repository.resolve(ticket);
    }

    public Ticket create(Form user, boolean initial) throws SQLException {
        String phone = checkPhone(user.phone());
        String name = checkName(user.name());
        String digest = passwords.forCreation(user.password(), initial);
        boolean admin = initial || Boolean.TRUE.equals(user.admin());
        Long id = repository.insert(name, phone, digest, admin, initial);
        if (id == null) throw new ApiError(409, initial ? "管理员已初始化，请直接登录" : "该手机号已登记");
        return new Ticket(id, 1L);
    }

    public List<User> users() throws SQLException {
        return repository.users();
    }

    public List<Person> people() throws SQLException {
        return repository.people();
    }

    public Ticket changePassword(Ticket ticket, String oldPassword, String newPassword) throws SQLException {
        String saved = repository.passwordHash(ticket);
        if (saved == null) throw new ApiError(401, "登录已失效，请重新登录");
        if (!passwords.matches(oldPassword, saved)) throw new ApiError(400, "原密码错误");
        if (!repository.replacePassword(ticket, passwords.hash(newPassword))) {
            throw new ApiError(401, "账号已变更，请重新登录");
        }
        return new Ticket(ticket.id(), ticket.revision() + 1);
    }

    public void update(Ticket operator, long id, Form user) throws SQLException {
        if (user.admin() == null || user.enabled() == null) throw new ApiError(400, "角色和启用状态不能为空");
        boolean reset = user.password() != null && !user.password().isEmpty();
        if (operator.id() == id && (!user.admin() || !user.enabled() || reset)) {
            throw new ApiError(400, "不能停用、降级或重置自己的账号，请从个人菜单修改密码");
        }
        String phone = checkPhone(user.phone());
        String name = checkName(user.name());
        String digest = reset ? passwords.hash(user.password()) : null;
        var profile = new AccountRepository.Profile(name, phone, user.admin(), user.enabled(), digest);
        try {
            boolean found = repository.update(id, profile, connection -> {
                // 修改自己的资料会使当前票据的版本号递增。
                var current = operator.id() == id ? new Ticket(id, operator.revision() + 1) : operator;
                if (!AccountRepository.isActiveAdmin(connection, current)) {
                    throw new ApiError(403, "管理员身份已变更，请重新登录");
                }
                if (!user.enabled()) transferTasks(connection, id, operator, user.transferTo());
            });
            if (!found) throw new ApiError(404, "用户不存在");
        } catch (SQLException problem) {
            if (problem.getErrorCode() == 19) throw new ApiError(409, "该手机号已登记");
            throw problem;
        }
    }

    private static void transferTasks(Connection connection, long id, Ticket operator, Long transferTo)
            throws SQLException {
        long recipient = transferTo == null ? operator.id() : transferTo;
        if (recipient == id || !AccountRepository.enabled(connection, recipient)) {
            throw new ApiError(400, "请选择其他在职员工接手待办");
        }
        HouseRepository.reassign(connection, id, recipient);
    }
}
