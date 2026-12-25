SELECT * FROM (
SELECT 0 as "LEDGER_ROW", NULL as "LEDGER_ENTRY", NULL as "LEDGER_LINE", CAST('Opening balance' AS VARCHAR(255)) as "Line", CAST(:fromDate AS DATE) as "Date", NULL as "Journal Entry Reference", NULL as "Note", NULL as "Account Code", NULL as "Account Name", NULL as "Customer Name", NULL as "Supplier Name", NULL as "Correspondent Accounts", NULL as "Debit", NULL as "Credit", (SELECT COALESCE(SUM(COALESCE(JournalEntryItem."JOURNAL_ENTRY_ITEM_DEBIT", 0) - COALESCE(JournalEntryItem."JOURNAL_ENTRY_ITEM_CREDIT", 0)), 0)
FROM "BOOKS_JOURNAL_ENTRY_ITEM" as JournalEntryItem
INNER JOIN "BOOKS_ACCOUNT_ANALYSIS_ACCOUNT_TREE" as AccountTree ON AccountTree."ACCOUNT_ID" = JournalEntryItem."JOURNAL_ENTRY_ITEM_ACCOUNT" AND AccountTree."ANCESTOR_ID" = :account
INNER JOIN "BOOKS_JOURNAL_ENTRY" as JournalEntry ON JournalEntryItem."JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY" = JournalEntry."JOURNAL_ENTRY_ID"
INNER JOIN "BOOKS_ACCOUNT" as Account_ ON JournalEntryItem."JOURNAL_ENTRY_ITEM_ACCOUNT" = Account_."ACCOUNT_ID"
LEFT JOIN "BOOKS_PARTNER" as Partner_Customer ON JournalEntryItem."JOURNAL_ENTRY_ITEM_CUSTOMER" = Partner_Customer."PARTNER_ID"
LEFT JOIN "BOOKS_PARTNER" as Partner_Supplier ON JournalEntryItem."JOURNAL_ENTRY_ITEM_SUPPLIER" = Partner_Supplier."PARTNER_ID"
WHERE JournalEntry."JOURNAL_ENTRY_ENTRY_DATE" < :fromDate AND JournalEntry."JOURNAL_ENTRY_POSTED" = 1) as "Balance"
UNION ALL
SELECT 1 as "LEDGER_ROW", JournalEntryItem."JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY" as "LEDGER_ENTRY", JournalEntryItem."JOURNAL_ENTRY_ITEM_ID" as "LEDGER_LINE", CAST(NULL AS VARCHAR(255)) as "Line", JournalEntry."JOURNAL_ENTRY_ENTRY_DATE" as "Date", JournalEntry."JOURNAL_ENTRY_REFERENCE" as "Journal Entry Reference", JournalEntryItem."JOURNAL_ENTRY_ITEM_NOTE" as "Note", Account_."ACCOUNT_CODE" as "Account Code", COALESCE(Account__LANG."Name", Account_."ACCOUNT_NAME") as "Account Name", Partner_Customer."PARTNER_NAME" as "Customer Name", Partner_Supplier."PARTNER_NAME" as "Supplier Name", (SELECT STRING_AGG(DISTINCT CAST(AccountCorrespondent."ACCOUNT_CODE" AS VARCHAR(255)), ', ' ORDER BY CAST(AccountCorrespondent."ACCOUNT_CODE" AS VARCHAR(255))) FROM "BOOKS_JOURNAL_ENTRY_ITEM" as JournalEntryItemCorrespondent INNER JOIN "BOOKS_ACCOUNT" as AccountCorrespondent ON JournalEntryItemCorrespondent."JOURNAL_ENTRY_ITEM_ACCOUNT" = AccountCorrespondent."ACCOUNT_ID" WHERE JournalEntryItemCorrespondent."JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY" = JournalEntryItem."JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY" AND JournalEntryItemCorrespondent."JOURNAL_ENTRY_ITEM_ID" <> JournalEntryItem."JOURNAL_ENTRY_ITEM_ID" AND ((COALESCE(JournalEntryItem."JOURNAL_ENTRY_ITEM_DEBIT", 0) <> 0 AND COALESCE(JournalEntryItemCorrespondent."JOURNAL_ENTRY_ITEM_CREDIT", 0) <> 0) OR (COALESCE(JournalEntryItem."JOURNAL_ENTRY_ITEM_CREDIT", 0) <> 0 AND COALESCE(JournalEntryItemCorrespondent."JOURNAL_ENTRY_ITEM_DEBIT", 0) <> 0))) as "Correspondent Accounts", COALESCE(JournalEntryItem."JOURNAL_ENTRY_ITEM_DEBIT", 0) as "Debit", COALESCE(JournalEntryItem."JOURNAL_ENTRY_ITEM_CREDIT", 0) as "Credit", (SELECT COALESCE(SUM(COALESCE(JournalEntryItem."JOURNAL_ENTRY_ITEM_DEBIT", 0) - COALESCE(JournalEntryItem."JOURNAL_ENTRY_ITEM_CREDIT", 0)), 0)
FROM "BOOKS_JOURNAL_ENTRY_ITEM" as JournalEntryItem
INNER JOIN "BOOKS_ACCOUNT_ANALYSIS_ACCOUNT_TREE" as AccountTree ON AccountTree."ACCOUNT_ID" = JournalEntryItem."JOURNAL_ENTRY_ITEM_ACCOUNT" AND AccountTree."ANCESTOR_ID" = :account
INNER JOIN "BOOKS_JOURNAL_ENTRY" as JournalEntry ON JournalEntryItem."JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY" = JournalEntry."JOURNAL_ENTRY_ID"
INNER JOIN "BOOKS_ACCOUNT" as Account_ ON JournalEntryItem."JOURNAL_ENTRY_ITEM_ACCOUNT" = Account_."ACCOUNT_ID"
LEFT JOIN "BOOKS_PARTNER" as Partner_Customer ON JournalEntryItem."JOURNAL_ENTRY_ITEM_CUSTOMER" = Partner_Customer."PARTNER_ID"
LEFT JOIN "BOOKS_PARTNER" as Partner_Supplier ON JournalEntryItem."JOURNAL_ENTRY_ITEM_SUPPLIER" = Partner_Supplier."PARTNER_ID"
WHERE JournalEntry."JOURNAL_ENTRY_ENTRY_DATE" < :fromDate AND JournalEntry."JOURNAL_ENTRY_POSTED" = 1) + SUM(COALESCE(JournalEntryItem."JOURNAL_ENTRY_ITEM_DEBIT", 0) - COALESCE(JournalEntryItem."JOURNAL_ENTRY_ITEM_CREDIT", 0)) OVER (ORDER BY JournalEntry."JOURNAL_ENTRY_ENTRY_DATE", JournalEntryItem."JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY", JournalEntryItem."JOURNAL_ENTRY_ITEM_ID") as "Balance"
FROM "BOOKS_JOURNAL_ENTRY_ITEM" as JournalEntryItem
INNER JOIN "BOOKS_ACCOUNT_ANALYSIS_ACCOUNT_TREE" as AccountTree ON AccountTree."ACCOUNT_ID" = JournalEntryItem."JOURNAL_ENTRY_ITEM_ACCOUNT" AND AccountTree."ANCESTOR_ID" = :account
INNER JOIN "BOOKS_JOURNAL_ENTRY" as JournalEntry ON JournalEntryItem."JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY" = JournalEntry."JOURNAL_ENTRY_ID"
INNER JOIN "BOOKS_ACCOUNT" as Account_ ON JournalEntryItem."JOURNAL_ENTRY_ITEM_ACCOUNT" = Account_."ACCOUNT_ID"
LEFT JOIN "BOOKS_ACCOUNT_LANG" as Account__LANG ON Account__LANG."Id" = Account_."ACCOUNT_ID" AND Account__LANG."Language" = :language
LEFT JOIN "BOOKS_PARTNER" as Partner_Customer ON JournalEntryItem."JOURNAL_ENTRY_ITEM_CUSTOMER" = Partner_Customer."PARTNER_ID"
LEFT JOIN "BOOKS_PARTNER" as Partner_Supplier ON JournalEntryItem."JOURNAL_ENTRY_ITEM_SUPPLIER" = Partner_Supplier."PARTNER_ID"
WHERE JournalEntry."JOURNAL_ENTRY_ENTRY_DATE" >= :fromDate AND JournalEntry."JOURNAL_ENTRY_ENTRY_DATE" <= :toDate AND JournalEntry."JOURNAL_ENTRY_POSTED" = 1
UNION ALL
SELECT 2 as "LEDGER_ROW", NULL as "LEDGER_ENTRY", NULL as "LEDGER_LINE", CAST('Closing balance' AS VARCHAR(255)) as "Line", CAST(:toDate AS DATE) as "Date", NULL as "Journal Entry Reference", NULL as "Note", NULL as "Account Code", NULL as "Account Name", NULL as "Customer Name", NULL as "Supplier Name", NULL as "Correspondent Accounts", COALESCE(SUM(COALESCE(JournalEntryItem."JOURNAL_ENTRY_ITEM_DEBIT", 0)), 0) as "Debit", COALESCE(SUM(COALESCE(JournalEntryItem."JOURNAL_ENTRY_ITEM_CREDIT", 0)), 0) as "Credit", (SELECT COALESCE(SUM(COALESCE(JournalEntryItem."JOURNAL_ENTRY_ITEM_DEBIT", 0) - COALESCE(JournalEntryItem."JOURNAL_ENTRY_ITEM_CREDIT", 0)), 0)
FROM "BOOKS_JOURNAL_ENTRY_ITEM" as JournalEntryItem
INNER JOIN "BOOKS_ACCOUNT_ANALYSIS_ACCOUNT_TREE" as AccountTree ON AccountTree."ACCOUNT_ID" = JournalEntryItem."JOURNAL_ENTRY_ITEM_ACCOUNT" AND AccountTree."ANCESTOR_ID" = :account
INNER JOIN "BOOKS_JOURNAL_ENTRY" as JournalEntry ON JournalEntryItem."JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY" = JournalEntry."JOURNAL_ENTRY_ID"
INNER JOIN "BOOKS_ACCOUNT" as Account_ ON JournalEntryItem."JOURNAL_ENTRY_ITEM_ACCOUNT" = Account_."ACCOUNT_ID"
LEFT JOIN "BOOKS_PARTNER" as Partner_Customer ON JournalEntryItem."JOURNAL_ENTRY_ITEM_CUSTOMER" = Partner_Customer."PARTNER_ID"
LEFT JOIN "BOOKS_PARTNER" as Partner_Supplier ON JournalEntryItem."JOURNAL_ENTRY_ITEM_SUPPLIER" = Partner_Supplier."PARTNER_ID"
WHERE JournalEntry."JOURNAL_ENTRY_ENTRY_DATE" < :fromDate AND JournalEntry."JOURNAL_ENTRY_POSTED" = 1) + COALESCE(SUM(COALESCE(JournalEntryItem."JOURNAL_ENTRY_ITEM_DEBIT", 0) - COALESCE(JournalEntryItem."JOURNAL_ENTRY_ITEM_CREDIT", 0)), 0) as "Balance"
FROM "BOOKS_JOURNAL_ENTRY_ITEM" as JournalEntryItem
INNER JOIN "BOOKS_ACCOUNT_ANALYSIS_ACCOUNT_TREE" as AccountTree ON AccountTree."ACCOUNT_ID" = JournalEntryItem."JOURNAL_ENTRY_ITEM_ACCOUNT" AND AccountTree."ANCESTOR_ID" = :account
INNER JOIN "BOOKS_JOURNAL_ENTRY" as JournalEntry ON JournalEntryItem."JOURNAL_ENTRY_ITEM_JOURNAL_ENTRY" = JournalEntry."JOURNAL_ENTRY_ID"
INNER JOIN "BOOKS_ACCOUNT" as Account_ ON JournalEntryItem."JOURNAL_ENTRY_ITEM_ACCOUNT" = Account_."ACCOUNT_ID"
LEFT JOIN "BOOKS_PARTNER" as Partner_Customer ON JournalEntryItem."JOURNAL_ENTRY_ITEM_CUSTOMER" = Partner_Customer."PARTNER_ID"
LEFT JOIN "BOOKS_PARTNER" as Partner_Supplier ON JournalEntryItem."JOURNAL_ENTRY_ITEM_SUPPLIER" = Partner_Supplier."PARTNER_ID"
WHERE JournalEntry."JOURNAL_ENTRY_ENTRY_DATE" >= :fromDate AND JournalEntry."JOURNAL_ENTRY_ENTRY_DATE" <= :toDate AND JournalEntry."JOURNAL_ENTRY_POSTED" = 1
) as LEDGER
ORDER BY LEDGER."LEDGER_ROW", LEDGER."Date", LEDGER."LEDGER_ENTRY", LEDGER."LEDGER_LINE"
