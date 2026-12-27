CREATE TABLE IF NOT EXISTS leases (
    id INTEGER PRIMARY KEY AUTOINCREMENT, house_id INTEGER NOT NULL REFERENCES houses(id),
    tenant TEXT NOT NULL, phone TEXT NOT NULL, start_date TEXT NOT NULL, end_date TEXT NOT NULL,
    rent INTEGER NOT NULL CHECK(rent>0), deposit INTEGER NOT NULL CHECK(deposit>=0),
    cycle INTEGER NOT NULL CHECK(cycle IN (1,3,6,12)), notes TEXT NOT NULL,
    creator_id INTEGER NOT NULL REFERENCES users(id), created_at INTEGER NOT NULL,
    checked_out TEXT, closed_by INTEGER REFERENCES users(id), closed_at INTEGER, closing_note TEXT,
    version INTEGER NOT NULL DEFAULT 1
);
--
CREATE INDEX IF NOT EXISTS lease_dates ON leases(house_id,start_date,end_date);
--
-- 续约独立建表，升级和恢复旧备份时不改写原租约或流水。
CREATE TABLE IF NOT EXISTS lease_renewals (
    renewal_id INTEGER PRIMARY KEY REFERENCES leases(id),
    previous_id INTEGER NOT NULL REFERENCES leases(id),
    cancelled_on TEXT,
    CHECK(previous_id < renewal_id)
);
--
CREATE UNIQUE INDEX IF NOT EXISTS lease_next ON lease_renewals(previous_id) WHERE cancelled_on IS NULL;
--
CREATE INDEX IF NOT EXISTS lease_previous ON lease_renewals(previous_id);
--
CREATE TABLE IF NOT EXISTS lease_payments (
    id INTEGER PRIMARY KEY AUTOINCREMENT, lease_id INTEGER NOT NULL REFERENCES leases(id),
    category TEXT NOT NULL CHECK(category IN ('租金','押金')), delta INTEGER NOT NULL CHECK(delta<>0),
    paid_on TEXT NOT NULL, note TEXT NOT NULL, operator_id INTEGER NOT NULL REFERENCES users(id),
    created_at INTEGER NOT NULL, voided_by INTEGER REFERENCES users(id), voided_at INTEGER, reason TEXT
);
--
CREATE INDEX IF NOT EXISTS lease_ledger ON lease_payments(lease_id,id);
--
CREATE INDEX IF NOT EXISTS lease_rent_cash ON lease_payments(paid_on,delta) WHERE category='租金' AND voided_by IS NULL;
--
-- 与日历无关的账务派生值。初次安装及恢复旧库后从租约及原始流水补齐。
CREATE TABLE IF NOT EXISTS lease_balance_index (
    lease_id INTEGER PRIMARY KEY REFERENCES leases(id) ON DELETE CASCADE,
    version INTEGER NOT NULL, first_unpaid TEXT NOT NULL,
    missing_deposit INTEGER NOT NULL, credit INTEGER NOT NULL
);
--
CREATE INDEX IF NOT EXISTS lease_list_order ON leases((checked_out IS NOT NULL),end_date,id DESC);
