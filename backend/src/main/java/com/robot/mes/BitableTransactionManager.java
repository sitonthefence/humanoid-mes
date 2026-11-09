package com.robot.mes;

import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.*;

/** Spring transaction boundaries stage changes, then publish one Feishu commit marker. */
@Component
@EnableTransactionManagement
public class BitableTransactionManager extends AbstractPlatformTransactionManager {
    private final BitableStore store;
    static final class Holder implements SmartTransactionObject {
        BitableStore.Transaction transaction;
        Holder(BitableStore.Transaction transaction) { this.transaction=transaction; }
        @Override public boolean isRollbackOnly() { return transaction!=null && transaction.rollbackOnly; }
        @Override public void flush() {}
    }
    public BitableTransactionManager(BitableStore store) { this.store=store; }
    @Override protected Object doGetTransaction() { return new Holder(store.current()); }
    @Override protected boolean isExistingTransaction(Object transaction) { return ((Holder)transaction).transaction!=null; }
    @Override protected void doBegin(Object transaction,TransactionDefinition definition) {
        store.begin(definition.isReadOnly()); ((Holder)transaction).transaction=store.current();
    }
    @Override protected void doCommit(DefaultTransactionStatus status) { store.commit(); }
    @Override protected void doRollback(DefaultTransactionStatus status) { /* Unpublished staged versions are invisible. */ }
    @Override protected void doSetRollbackOnly(DefaultTransactionStatus status) { ((Holder)status.getTransaction()).transaction.rollbackOnly=true; }
    @Override protected void doCleanupAfterCompletion(Object transaction) { store.end(); }
}
