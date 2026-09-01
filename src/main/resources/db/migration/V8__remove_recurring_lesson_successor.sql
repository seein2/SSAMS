CREATE TEMPORARY TABLE recurring_lesson_v8_migration_guard (
    violation_count BIGINT NOT NULL,
    CONSTRAINT chk_recurring_lesson_v8_migration_safe
        CHECK (violation_count = 0)
);

INSERT INTO recurring_lesson_v8_migration_guard (violation_count)
SELECT COUNT(*)
FROM recurring_lesson
WHERE start_date > DATE(DATE_ADD(UTC_TIMESTAMP(), INTERVAL 9 HOUR))
   OR (
        successor_id IS NOT NULL
        AND (
            end_date IS NULL
            OR end_date >= DATE(DATE_ADD(UTC_TIMESTAMP(), INTERVAL 9 HOUR))
        )
   );

DROP TEMPORARY TABLE recurring_lesson_v8_migration_guard;

UPDATE recurring_lesson
SET end_date = NULL
WHERE end_date > DATE(DATE_ADD(UTC_TIMESTAMP(), INTERVAL 9 HOUR));

ALTER TABLE recurring_lesson
    DROP FOREIGN KEY fk_recurring_lesson_successor,
    DROP INDEX uk_recurring_lesson_successor,
    DROP COLUMN successor_id;
