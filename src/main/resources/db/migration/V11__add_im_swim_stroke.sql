ALTER TABLE swim_record
    DROP CHECK chk_swim_record_stroke,
    ADD CONSTRAINT chk_swim_record_stroke
        CHECK (stroke IN ('FREESTYLE', 'BACKSTROKE', 'BREASTSTROKE', 'BUTTERFLY', 'IM')),
    MODIFY COLUMN stroke VARCHAR(30) NOT NULL COMMENT '자유형, 배영, 평영, 접영, 개인혼영';
