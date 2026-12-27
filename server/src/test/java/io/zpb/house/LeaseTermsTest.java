package io.zpb.house;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.zpb.house.exception.ApiError;
import io.zpb.house.model.LeaseTerms;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class LeaseTermsTest {
    @Test
    void preservesCentsAndTrimsContactDetails() {
        var terms = LeaseTerms.validate(
                " 林女士 ",
                " 18000000001 ",
                "2028-02-29",
                "2029-02-28",
                new BigDecimal("1000.10"),
                BigDecimal.ZERO,
                3,
                " 续约 ");
        assertEquals("林女士", terms.tenant());
        assertEquals("18000000001", terms.phone());
        assertEquals("续约", terms.notes());
        assertEquals(100010L, terms.rent());
        assertEquals(0L, terms.deposit());
    }

    @Test
    void rejectsInvalidTermsBeforeStartingTransaction() {
        assertThrows(
                ApiError.class,
                () -> LeaseTerms.validate(
                        "林女士", "18000000001", "2028-01-02", "2028-01-01", BigDecimal.ONE, BigDecimal.ZERO, 1, ""));
        assertThrows(
                ApiError.class,
                () -> LeaseTerms.validate(
                        "林女士",
                        "18000000001",
                        "2028-01-01",
                        "2028-01-02",
                        new BigDecimal("0.001"),
                        BigDecimal.ZERO,
                        1,
                        ""));
        assertThrows(
                ApiError.class,
                () -> LeaseTerms.validate(
                        "林女士", "18000000001", "2028-01-01", "2028-01-02", BigDecimal.ONE, BigDecimal.ZERO, 2, ""));
    }
}
