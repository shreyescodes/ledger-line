package dev.ledgerline.ledger;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.test.context.TestPropertySource;

/** Shares the postings to a tenant's account for fees among four parts (ADR-0047). By default there is one. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@TestPropertySource(properties = "ledger.posting.fee-parts=4")
@interface WithFeeParts {}
