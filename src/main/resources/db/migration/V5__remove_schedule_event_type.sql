UPDATE schedule_event
SET title = CASE event_type
    WHEN 'COMPETITION' THEN '대회'
    WHEN 'MAKEUP' THEN '보충수업'
    WHEN 'OTHER' THEN TRIM(title)
END,
    event_type = 'OTHER';

ALTER TABLE schedule_event
    DROP CHECK chk_schedule_event_title,
    DROP CHECK chk_schedule_event_type,
    DROP COLUMN event_type,
    MODIFY COLUMN title VARCHAR(100) NOT NULL,
    ADD CONSTRAINT chk_schedule_event_title CHECK (
        title = TRIM(title)
        AND CHAR_LENGTH(TRIM(title)) BETWEEN 1 AND 100
    );
