package dev.ledgerline.payment.application;

import dev.ledgerline.common.audit.AuditTrail;
import dev.ledgerline.common.id.IdGenerator;
import dev.ledgerline.payment.domain.AccountKind;
import dev.ledgerline.payment.domain.PaymentAddress;
import dev.ledgerline.payment.domain.PaymentException.AddressTaken;
import dev.ledgerline.payment.domain.PaymentException.UnknownAddress;
import dev.ledgerline.payment.domain.TenantId;
import dev.ledgerline.payment.domain.Vpa;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Gives accounts addresses, and finds the account behind one (ADR-0033). */
public final class AddressService {

    private static final Set<AccountKind> HOLDERS = Set.of(AccountKind.CUSTOMER_WALLET, AccountKind.MERCHANT);

    private final Transactions transactions;
    private final AddressStore addresses;
    private final AccountCheck accounts;
    private final PaymentChanges changes;
    private final AuditTrail audit;
    private final IdGenerator ids;

    public AddressService(
            Transactions transactions,
            AddressStore addresses,
            AccountCheck accounts,
            PaymentChanges changes,
            AuditTrail audit,
            IdGenerator ids) {
        this.transactions = transactions;
        this.addresses = addresses;
        this.accounts = accounts;
        this.changes = changes;
        this.audit = audit;
        this.ids = ids;
    }

    /**
     * The result of a registration.
     *
     * @param created false if the account had this address already
     */
    public record Registration(PaymentAddress address, boolean created) {}

    /**
     * Lets an address lead to this account. Doing it again changes nothing, so it needs no
     * idempotency key. An account can take back an address that it gave up; nobody else can have it.
     */
    public Registration register(TenantId tenant, Vpa vpa, UUID account) {
        var _ = accounts.require(tenant, account, HOLDERS);
        return transactions.inTransaction(() -> {
            PaymentAddress wanted = new PaymentAddress(ids.next(), tenant, vpa, account, changes.now(), null);
            if (addresses.insert(wanted)) {
                audit.changed(target(wanted));
                return new Registration(wanted, true);
            }
            PaymentAddress known = addresses.find(tenant, vpa).orElseThrow();
            if (!known.account().equals(account)) {
                throw new AddressTaken();
            }
            if (known.inUse()) {
                return new Registration(known, false);
            }
            PaymentAddress takenBack = known.takenBack();
            addresses.save(takenBack);
            audit.changed(target(takenBack));
            return new Registration(takenBack, false);
        });
    }

    public PaymentAddress view(TenantId tenant, UUID id) {
        return addresses.find(tenant, id).filter(PaymentAddress::inUse).orElseThrow(UnknownAddress::new);
    }

    public List<PaymentAddress> of(TenantId tenant, UUID account) {
        return addresses.inUse(tenant, account);
    }

    /** From now on nobody can pay to it. Giving up an address twice is fine. */
    public void release(TenantId tenant, UUID id) {
        transactions.inTransaction(() -> {
            PaymentAddress address = addresses.find(tenant, id).orElseThrow(UnknownAddress::new);
            if (address.inUse()) {
                addresses.save(address.released(changes.now()));
                audit.changed(target(address));
            }
            return null;
        });
    }

    /** Where the address leads. */
    public PaymentAddress resolve(TenantId tenant, Vpa vpa) {
        return addresses.find(tenant, vpa).filter(PaymentAddress::inUse).orElseThrow(UnknownAddress::new);
    }

    /** The id and not the address: the audit log is kept forever, and an address is personal data. */
    private static String target(PaymentAddress address) {
        return "payment address " + address.id();
    }
}
