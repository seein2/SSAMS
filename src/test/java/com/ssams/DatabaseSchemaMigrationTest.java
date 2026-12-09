package com.ssams;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class DatabaseSchemaMigrationTest {

    private static final List<String> EXPECTED_TABLES = List.of(
            "account_invitation",
            "app_user",
            "child",
            "facility_closure",
            "holiday_sync_state",
            "interval_record",
            "interval_record_submission",
            "notice",
            "notice_image",
            "notice_image_deletion",
            "notice_target_child",
            "page_view",
            "parent_notice_read",
            "push_subscription",
            "recurring_lesson",
            "recurring_lesson_attendance",
            "recurring_lesson_conflict_guard",
            "recurring_lesson_occurrence",
            "recurring_lesson_participation",
            "recurring_lesson_weekday",
            "schedule_event",
            "schedule_event_target",
            "swim_record"
    );

    private static final List<String> EXPECTED_COLUMN_METADATA = """
            account_invitation|01|id|bigint|NO|<NULL>|auto_increment|<NULL>|<NULL>
            account_invitation|02|user_id|bigint|NO|<NULL>||<NULL>|<NULL>
            account_invitation|03|token_hash|char(64)|NO|<NULL>||ascii|ascii_bin
            account_invitation|04|expires_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            account_invitation|05|accepted_at|datetime(6)|YES|<NULL>||<NULL>|<NULL>
            account_invitation|06|revoked_at|datetime(6)|YES|<NULL>||<NULL>|<NULL>
            account_invitation|07|created_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            app_user|01|id|bigint|NO|<NULL>|auto_increment|<NULL>|<NULL>
            app_user|02|role|varchar(30)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            app_user|03|login_id|varchar(100)|YES|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            app_user|04|password_hash|varchar(255)|YES|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            app_user|05|name|varchar(100)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            app_user|06|phone|varchar(30)|YES|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            app_user|07|email|varchar(254)|YES|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            app_user|08|preferred_lang|varchar(10)|NO|ko||utf8mb4|utf8mb4_0900_ai_ci
            app_user|09|status|varchar(30)|NO|INVITED||utf8mb4|utf8mb4_0900_ai_ci
            app_user|10|created_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            app_user|11|updated_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            child|01|id|bigint|NO|<NULL>|auto_increment|<NULL>|<NULL>
            child|02|parent_id|bigint|NO|<NULL>||<NULL>|<NULL>
            child|03|name|varchar(100)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            child|04|birth_date|date|YES|<NULL>||<NULL>|<NULL>
            child|05|gender|varchar(30)|YES|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            child|06|swim_level|varchar(30)|NO|UNASSESSED||utf8mb4|utf8mb4_0900_ai_ci
            child|07|health_note|varchar(1000)|YES|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            child|08|status|varchar(30)|NO|ACTIVE||utf8mb4|utf8mb4_0900_ai_ci
            child|09|created_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            child|10|updated_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            facility_closure|01|id|bigint|NO|<NULL>|auto_increment|<NULL>|<NULL>
            facility_closure|02|version|bigint|NO|0||<NULL>|<NULL>
            facility_closure|03|source|varchar(30)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            facility_closure|04|closure_date|date|NO|<NULL>||<NULL>|<NULL>
            facility_closure|05|name|varchar(100)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            facility_closure|06|status|varchar(30)|NO|ACTIVE||utf8mb4|utf8mb4_0900_ai_ci
            facility_closure|07|official_synced_at|datetime(6)|YES|<NULL>||<NULL>|<NULL>
            facility_closure|08|created_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            facility_closure|09|updated_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            holiday_sync_state|01|sync_year|int|NO|<NULL>||<NULL>|<NULL>
            holiday_sync_state|02|version|bigint|NO|0||<NULL>|<NULL>
            holiday_sync_state|03|last_attempt_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            holiday_sync_state|04|last_success_at|datetime(6)|YES|<NULL>||<NULL>|<NULL>
            holiday_sync_state|05|last_failure_code|varchar(50)|YES|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            holiday_sync_state|06|created_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            holiday_sync_state|07|updated_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            interval_record|01|id|bigint|NO|<NULL>|auto_increment|<NULL>|<NULL>
            interval_record|02|child_id|bigint|NO|<NULL>||<NULL>|<NULL>
            interval_record|03|performed_on|date|NO|<NULL>||<NULL>|<NULL>
            interval_record|04|stroke|varchar(30)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            interval_record|05|distance_m|int|NO|<NULL>||<NULL>|<NULL>
            interval_record|06|target_interval_ms|int|NO|<NULL>||<NULL>|<NULL>
            interval_record|07|repetitions|int|NO|<NULL>||<NULL>|<NULL>
            interval_record|08|created_by|bigint|NO|<NULL>||<NULL>|<NULL>
            interval_record|09|created_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            interval_record|10|client_session_id|varchar(36)|NO|<NULL>||ascii|ascii_bin
            interval_record|11|student_order|int|NO|<NULL>||<NULL>|<NULL>
            interval_record|12|child_name|varchar(100)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            interval_record|13|completed_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            interval_record|14|rounds_json|longtext|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            interval_record_submission|01|token|char(36)|NO|<NULL>||ascii|ascii_bin
            interval_record_submission|02|actor_id|bigint|NO|<NULL>||<NULL>|<NULL>
            interval_record_submission|03|payload_hash|char(64)|NO|<NULL>||ascii|ascii_bin
            interval_record_submission|04|completed|tinyint(1)|NO|0||<NULL>|<NULL>
            interval_record_submission|05|created_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            notice|01|id|bigint|NO|<NULL>|auto_increment|<NULL>|<NULL>
            notice|02|version|bigint|NO|0||<NULL>|<NULL>
            notice|03|title|varchar(100)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            notice|04|body|text|YES|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            notice|05|audience|varchar(30)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            notice|06|created_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            notice|07|updated_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            notice|08|image_count|int|NO|0||<NULL>|<NULL>
            notice|09|show_as_new|tinyint(1)|NO|0||<NULL>|<NULL>
            notice_image|01|image_id|varchar(36)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            notice_image|02|notice_id|bigint|NO|<NULL>||<NULL>|<NULL>
            notice_image|03|storage_key|varchar(50)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            notice_image|04|format|varchar(10)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            notice_image|05|size_bytes|bigint|NO|<NULL>||<NULL>|<NULL>
            notice_image|06|width|int|NO|<NULL>||<NULL>|<NULL>
            notice_image|07|height|int|NO|<NULL>||<NULL>|<NULL>
            notice_image|08|display_order|int|NO|<NULL>||<NULL>|<NULL>
            notice_image_deletion|01|storage_key|varchar(50)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            notice_image_deletion|02|created_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            notice_target_child|01|notice_id|bigint|NO|<NULL>||<NULL>|<NULL>
            notice_target_child|02|child_id|bigint|NO|<NULL>||<NULL>|<NULL>
            page_view|01|id|bigint|NO|<NULL>|auto_increment|<NULL>|<NULL>
            page_view|02|user_id|bigint|NO|<NULL>||<NULL>|<NULL>
            page_view|03|visit_no|bigint|NO|<NULL>||<NULL>|<NULL>
            page_view|04|screen_code|varchar(50)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            page_view|05|viewed_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            parent_notice_read|01|parent_id|bigint|NO|<NULL>||<NULL>|<NULL>
            parent_notice_read|02|notice_id|bigint|NO|<NULL>||<NULL>|<NULL>
            parent_notice_read|03|read_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            push_subscription|01|id|bigint|NO|<NULL>|auto_increment|<NULL>|<NULL>
            push_subscription|02|user_id|bigint|NO|<NULL>||<NULL>|<NULL>
            push_subscription|03|device_token|varchar(43)|NO|<NULL>||ascii|ascii_bin
            push_subscription|04|endpoint_hash|varchar(64)|NO|<NULL>||ascii|ascii_bin
            push_subscription|05|endpoint|varchar(2048)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            push_subscription|06|p256dh|varchar(87)|NO|<NULL>||ascii|ascii_bin
            push_subscription|07|auth|varchar(22)|NO|<NULL>||ascii|ascii_bin
            push_subscription|08|created_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            push_subscription|09|updated_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson|01|id|bigint|NO|<NULL>|auto_increment|<NULL>|<NULL>
            recurring_lesson|02|start_date|date|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson|03|end_date|date|YES|<NULL>||<NULL>|<NULL>
            recurring_lesson|04|start_time|time(6)|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson|05|created_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson|06|updated_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson_attendance|01|id|bigint|NO|<NULL>|auto_increment|<NULL>|<NULL>
            recurring_lesson_attendance|02|recurring_lesson_occurrence_id|bigint|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson_attendance|03|child_id|bigint|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson_attendance|04|status|varchar(30)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            recurring_lesson_attendance|05|created_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson_attendance|06|updated_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson_conflict_guard|01|guard_id|tinyint|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson_occurrence|01|id|bigint|NO|<NULL>|auto_increment|<NULL>|<NULL>
            recurring_lesson_occurrence|02|version|bigint|NO|0||<NULL>|<NULL>
            recurring_lesson_occurrence|03|recurring_lesson_id|bigint|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson_occurrence|04|lesson_date|date|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson_occurrence|05|status|varchar(30)|NO|NORMAL||utf8mb4|utf8mb4_0900_ai_ci
            recurring_lesson_occurrence|06|changed_start_time|time(6)|YES|<NULL>||<NULL>|<NULL>
            recurring_lesson_occurrence|07|attendance_revision|bigint|NO|0||<NULL>|<NULL>
            recurring_lesson_occurrence|08|created_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson_occurrence|09|updated_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson_participation|01|id|bigint|NO|<NULL>|auto_increment|<NULL>|<NULL>
            recurring_lesson_participation|02|recurring_lesson_id|bigint|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson_participation|03|child_id|bigint|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson_participation|04|start_date|date|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson_participation|05|end_date|date|YES|<NULL>||<NULL>|<NULL>
            recurring_lesson_participation|06|created_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson_participation|07|updated_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson_weekday|01|recurring_lesson_id|bigint|NO|<NULL>||<NULL>|<NULL>
            recurring_lesson_weekday|02|weekday|varchar(10)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            schedule_event|01|id|bigint|NO|<NULL>|auto_increment|<NULL>|<NULL>
            schedule_event|02|version|bigint|NO|0||<NULL>|<NULL>
            schedule_event|03|title|varchar(100)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            schedule_event|04|target_scope|varchar(30)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            schedule_event|05|start_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            schedule_event|06|status|varchar(30)|NO|ACTIVE||utf8mb4|utf8mb4_0900_ai_ci
            schedule_event|07|created_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            schedule_event|08|updated_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            schedule_event_target|01|event_id|bigint|NO|<NULL>||<NULL>|<NULL>
            schedule_event_target|02|child_id|bigint|NO|<NULL>||<NULL>|<NULL>
            swim_record|01|id|bigint|NO|<NULL>|auto_increment|<NULL>|<NULL>
            swim_record|02|child_id|bigint|NO|<NULL>||<NULL>|<NULL>
            swim_record|03|measured_on|date|NO|<NULL>||<NULL>|<NULL>
            swim_record|04|stroke|varchar(30)|NO|<NULL>||utf8mb4|utf8mb4_0900_ai_ci
            swim_record|05|distance_m|int|NO|<NULL>||<NULL>|<NULL>
            swim_record|06|elapsed_ms|int|NO|<NULL>||<NULL>|<NULL>
            swim_record|07|created_by|bigint|NO|<NULL>||<NULL>|<NULL>
            swim_record|08|version|bigint|NO|0||<NULL>|<NULL>
            swim_record|09|created_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            swim_record|10|updated_at|datetime(6)|NO|<NULL>||<NULL>|<NULL>
            """.lines().toList();

    private static final List<String> EXPECTED_INDEXES = List.of(
            "account_invitation:PRIMARY:UNIQUE:id",
            "account_invitation:idx_account_invitation_user_open:NON_UNIQUE:user_id,accepted_at,revoked_at,id",
            "account_invitation:uk_account_invitation_token_hash:UNIQUE:token_hash",
            "app_user:PRIMARY:UNIQUE:id",
            "app_user:uk_app_user_login_id:UNIQUE:login_id",
            "child:PRIMARY:UNIQUE:id",
            "child:idx_child_parent_status:NON_UNIQUE:parent_id,status",
            "facility_closure:PRIMARY:UNIQUE:id",
            "facility_closure:idx_facility_closure_date_status_source:NON_UNIQUE:closure_date,status,source,id",
            "facility_closure:uk_facility_closure_source_date:UNIQUE:source,closure_date",
            "holiday_sync_state:PRIMARY:UNIQUE:sync_year",
            "interval_record:PRIMARY:UNIQUE:id",
            "interval_record:fk_interval_record_creator:NON_UNIQUE:created_by",
            "interval_record:idx_interval_record_child_date_id:NON_UNIQUE:child_id,performed_on,id",
            "interval_record:idx_interval_record_session_date:NON_UNIQUE:student_order,performed_on,completed_at,id",
            "interval_record:uk_interval_record_session_child:UNIQUE:client_session_id,child_id",
            "interval_record:uk_interval_record_session_order:UNIQUE:client_session_id,student_order",
            "interval_record_submission:PRIMARY:UNIQUE:token",
            "interval_record_submission:fk_interval_submission_actor:NON_UNIQUE:actor_id",
            "notice:PRIMARY:UNIQUE:id",
            "notice:idx_notice_created_id:NON_UNIQUE:created_at,id",
            "notice:idx_notice_updated_id:NON_UNIQUE:updated_at,id",
            "notice_image:PRIMARY:UNIQUE:image_id",
            "notice_image:uk_notice_image_key:UNIQUE:storage_key",
            "notice_image:uk_notice_image_order:UNIQUE:notice_id,display_order",
            "notice_image_deletion:PRIMARY:UNIQUE:storage_key",
            "notice_target_child:PRIMARY:UNIQUE:notice_id,child_id",
            "notice_target_child:idx_notice_target_child:NON_UNIQUE:child_id,notice_id",
            "page_view:PRIMARY:UNIQUE:id",
            "page_view:idx_page_view_user_visit:NON_UNIQUE:user_id,visit_no,viewed_at",
            "page_view:idx_page_view_viewed_at:NON_UNIQUE:viewed_at",
            "parent_notice_read:PRIMARY:UNIQUE:parent_id,notice_id",
            "parent_notice_read:idx_parent_notice_read_notice:NON_UNIQUE:notice_id",
            "push_subscription:PRIMARY:UNIQUE:id",
            "push_subscription:idx_push_user:NON_UNIQUE:user_id",
            "push_subscription:uk_push_device_token:UNIQUE:device_token",
            "push_subscription:uk_push_endpoint_hash:UNIQUE:endpoint_hash",
            "recurring_lesson:PRIMARY:UNIQUE:id",
            "recurring_lesson:idx_recurring_lesson_period:NON_UNIQUE:start_date,end_date,id",
            "recurring_lesson:idx_recurring_lesson_time_period:NON_UNIQUE:start_time,start_date,end_date,id",
            "recurring_lesson_attendance:PRIMARY:UNIQUE:id",
            "recurring_lesson_attendance:idx_recurring_lesson_attendance_child_occurrence:NON_UNIQUE:child_id,recurring_lesson_occurrence_id,id",
            "recurring_lesson_attendance:uk_recurring_lesson_attendance_occurrence_child:UNIQUE:recurring_lesson_occurrence_id,child_id",
            "recurring_lesson_conflict_guard:PRIMARY:UNIQUE:guard_id",
            "recurring_lesson_occurrence:PRIMARY:UNIQUE:id",
            "recurring_lesson_occurrence:idx_recurring_lesson_occurrence_date:NON_UNIQUE:lesson_date,status,recurring_lesson_id,id",
            "recurring_lesson_occurrence:uk_recurring_lesson_occurrence_lesson_date:UNIQUE:recurring_lesson_id,lesson_date",
            "recurring_lesson_participation:PRIMARY:UNIQUE:id",
            "recurring_lesson_participation:idx_lesson_participation_child_period:NON_UNIQUE:child_id,start_date,end_date,recurring_lesson_id",
            "recurring_lesson_participation:idx_lesson_participation_lesson_child_period:NON_UNIQUE:recurring_lesson_id,child_id,start_date,end_date",
            "recurring_lesson_weekday:PRIMARY:UNIQUE:recurring_lesson_id,weekday",
            "recurring_lesson_weekday:idx_recurring_lesson_weekday_lookup:NON_UNIQUE:weekday,recurring_lesson_id",
            "schedule_event:PRIMARY:UNIQUE:id",
            "schedule_event:idx_schedule_event_status_start_at:NON_UNIQUE:status,start_at,id",
            "schedule_event_target:PRIMARY:UNIQUE:event_id,child_id",
            "schedule_event_target:idx_schedule_event_target_child:NON_UNIQUE:child_id,event_id",
            "swim_record:PRIMARY:UNIQUE:id",
            "swim_record:fk_swim_record_creator:NON_UNIQUE:created_by",
            "swim_record:idx_swim_record_child_event_time:NON_UNIQUE:child_id,stroke,distance_m,elapsed_ms",
            "swim_record:idx_swim_record_date_id:NON_UNIQUE:measured_on,id",
            "swim_record:uk_swim_record_child_date_event:UNIQUE:child_id,measured_on,stroke,distance_m"
    );

    private static final List<String> EXPECTED_FOREIGN_KEYS = List.of(
            "fk_account_invitation_user:account_invitation(user_id)->app_user(id):NONE:NO ACTION:RESTRICT",
            "fk_child_parent:child(parent_id)->app_user(id):NONE:NO ACTION:RESTRICT",
            "fk_interval_record_child:interval_record(child_id)->child(id):NONE:NO ACTION:RESTRICT",
            "fk_interval_record_creator:interval_record(created_by)->app_user(id):NONE:NO ACTION:RESTRICT",
            "fk_interval_submission_actor:interval_record_submission(actor_id)->app_user(id):NONE:NO ACTION:RESTRICT",
            "fk_notice_image_notice:notice_image(notice_id)->notice(id):NONE:NO ACTION:CASCADE",
            "fk_notice_target_child:notice_target_child(child_id)->child(id):NONE:NO ACTION:RESTRICT",
            "fk_notice_target_notice:notice_target_child(notice_id)->notice(id):NONE:NO ACTION:CASCADE",
            "fk_page_view_user:page_view(user_id)->app_user(id):NONE:NO ACTION:CASCADE",
            "fk_parent_notice_read_notice:parent_notice_read(notice_id)->notice(id):NONE:NO ACTION:CASCADE",
            "fk_parent_notice_read_parent:parent_notice_read(parent_id)->app_user(id):NONE:NO ACTION:CASCADE",
            "fk_push_user:push_subscription(user_id)->app_user(id):NONE:NO ACTION:CASCADE",
            "fk_recurring_lesson_attendance_child:recurring_lesson_attendance(child_id)"
                    + "->child(id):NONE:NO ACTION:RESTRICT",
            "fk_recurring_lesson_attendance_occurrence:recurring_lesson_attendance(recurring_lesson_occurrence_id)"
                    + "->recurring_lesson_occurrence(id):NONE:NO ACTION:RESTRICT",
            "fk_recurring_lesson_occurrence_lesson:recurring_lesson_occurrence(recurring_lesson_id)"
                    + "->recurring_lesson(id):NONE:NO ACTION:RESTRICT",
            "fk_recurring_lesson_participation_child:recurring_lesson_participation(child_id)"
                    + "->child(id):NONE:NO ACTION:RESTRICT",
            "fk_recurring_lesson_participation_lesson:recurring_lesson_participation(recurring_lesson_id)"
                    + "->recurring_lesson(id):NONE:NO ACTION:RESTRICT",
            "fk_recurring_lesson_weekday_lesson:recurring_lesson_weekday(recurring_lesson_id)"
                    + "->recurring_lesson(id):NONE:NO ACTION:RESTRICT",
            "fk_schedule_event_target_child:schedule_event_target(child_id)"
                    + "->child(id):NONE:NO ACTION:RESTRICT",
            "fk_schedule_event_target_event:schedule_event_target(event_id)"
                    + "->schedule_event(id):NONE:NO ACTION:RESTRICT",
            "fk_swim_record_child:swim_record(child_id)->child(id):NONE:NO ACTION:RESTRICT",
            "fk_swim_record_creator:swim_record(created_by)->app_user(id):NONE:NO ACTION:RESTRICT"
    );

    private static final List<String> EXPECTED_CONSTRAINT_METADATA = """
            account_invitation|chk_account_invitation_expiration|CHECK|YES
            account_invitation|chk_account_invitation_terminal_state|CHECK|YES
            account_invitation|fk_account_invitation_user|FOREIGN KEY|YES
            account_invitation|PRIMARY|PRIMARY KEY|YES
            account_invitation|uk_account_invitation_token_hash|UNIQUE|YES
            app_user|chk_app_user_invited_credentials|CHECK|YES
            app_user|PRIMARY|PRIMARY KEY|YES
            app_user|uk_app_user_login_id|UNIQUE|YES
            child|fk_child_parent|FOREIGN KEY|YES
            child|PRIMARY|PRIMARY KEY|YES
            facility_closure|chk_facility_closure_name|CHECK|YES
            facility_closure|chk_facility_closure_source|CHECK|YES
            facility_closure|chk_facility_closure_status|CHECK|YES
            facility_closure|chk_facility_closure_sync_source|CHECK|YES
            facility_closure|PRIMARY|PRIMARY KEY|YES
            facility_closure|uk_facility_closure_source_date|UNIQUE|YES
            holiday_sync_state|chk_holiday_sync_state_failure_code|CHECK|YES
            holiday_sync_state|chk_holiday_sync_state_year|CHECK|YES
            holiday_sync_state|PRIMARY|PRIMARY KEY|YES
            interval_record|chk_interval_record_distance|CHECK|YES
            interval_record|chk_interval_record_repetitions|CHECK|YES
            interval_record|chk_interval_record_rounds|CHECK|YES
            interval_record|chk_interval_record_stroke|CHECK|YES
            interval_record|chk_interval_record_student_order|CHECK|YES
            interval_record|chk_interval_record_target_interval|CHECK|YES
            interval_record|fk_interval_record_child|FOREIGN KEY|YES
            interval_record|fk_interval_record_creator|FOREIGN KEY|YES
            interval_record|PRIMARY|PRIMARY KEY|YES
            interval_record|uk_interval_record_session_child|UNIQUE|YES
            interval_record|uk_interval_record_session_order|UNIQUE|YES
            interval_record_submission|chk_interval_submission_completed|CHECK|YES
            interval_record_submission|fk_interval_submission_actor|FOREIGN KEY|YES
            interval_record_submission|PRIMARY|PRIMARY KEY|YES
            notice|chk_notice_audience|CHECK|YES
            notice|chk_notice_body|CHECK|YES
            notice|chk_notice_image_count|CHECK|YES
            notice|chk_notice_title|CHECK|YES
            notice|chk_notice_version|CHECK|YES
            notice|PRIMARY|PRIMARY KEY|YES
            notice_image|chk_notice_image_dimensions|CHECK|YES
            notice_image|chk_notice_image_format|CHECK|YES
            notice_image|chk_notice_image_order|CHECK|YES
            notice_image|chk_notice_image_size|CHECK|YES
            notice_image|fk_notice_image_notice|FOREIGN KEY|YES
            notice_image|PRIMARY|PRIMARY KEY|YES
            notice_image|uk_notice_image_key|UNIQUE|YES
            notice_image|uk_notice_image_order|UNIQUE|YES
            notice_image_deletion|PRIMARY|PRIMARY KEY|YES
            notice_target_child|fk_notice_target_child|FOREIGN KEY|YES
            notice_target_child|fk_notice_target_notice|FOREIGN KEY|YES
            notice_target_child|PRIMARY|PRIMARY KEY|YES
            page_view|chk_page_view_visit_no|CHECK|YES
            page_view|fk_page_view_user|FOREIGN KEY|YES
            page_view|PRIMARY|PRIMARY KEY|YES
            parent_notice_read|fk_parent_notice_read_notice|FOREIGN KEY|YES
            parent_notice_read|fk_parent_notice_read_parent|FOREIGN KEY|YES
            parent_notice_read|PRIMARY|PRIMARY KEY|YES
            push_subscription|fk_push_user|FOREIGN KEY|YES
            push_subscription|PRIMARY|PRIMARY KEY|YES
            push_subscription|uk_push_device_token|UNIQUE|YES
            push_subscription|uk_push_endpoint_hash|UNIQUE|YES
            recurring_lesson|chk_recurring_lesson_date_range|CHECK|YES
            recurring_lesson|PRIMARY|PRIMARY KEY|YES
            recurring_lesson_attendance|chk_recurring_lesson_attendance_status|CHECK|YES
            recurring_lesson_attendance|fk_recurring_lesson_attendance_child|FOREIGN KEY|YES
            recurring_lesson_attendance|fk_recurring_lesson_attendance_occurrence|FOREIGN KEY|YES
            recurring_lesson_attendance|PRIMARY|PRIMARY KEY|YES
            recurring_lesson_attendance|uk_recurring_lesson_attendance_occurrence_child|UNIQUE|YES
            recurring_lesson_conflict_guard|chk_recurring_lesson_conflict_guard_singleton|CHECK|YES
            recurring_lesson_conflict_guard|PRIMARY|PRIMARY KEY|YES
            recurring_lesson_occurrence|chk_recurring_lesson_occurrence_attendance_revision|CHECK|YES
            recurring_lesson_occurrence|chk_recurring_lesson_occurrence_changed_time|CHECK|YES
            recurring_lesson_occurrence|chk_recurring_lesson_occurrence_status|CHECK|YES
            recurring_lesson_occurrence|fk_recurring_lesson_occurrence_lesson|FOREIGN KEY|YES
            recurring_lesson_occurrence|PRIMARY|PRIMARY KEY|YES
            recurring_lesson_occurrence|uk_recurring_lesson_occurrence_lesson_date|UNIQUE|YES
            recurring_lesson_participation|chk_recurring_lesson_participation_date_range|CHECK|YES
            recurring_lesson_participation|fk_recurring_lesson_participation_child|FOREIGN KEY|YES
            recurring_lesson_participation|fk_recurring_lesson_participation_lesson|FOREIGN KEY|YES
            recurring_lesson_participation|PRIMARY|PRIMARY KEY|YES
            recurring_lesson_weekday|fk_recurring_lesson_weekday_lesson|FOREIGN KEY|YES
            recurring_lesson_weekday|PRIMARY|PRIMARY KEY|YES
            schedule_event|chk_schedule_event_status|CHECK|YES
            schedule_event|chk_schedule_event_target_scope|CHECK|YES
            schedule_event|chk_schedule_event_title|CHECK|YES
            schedule_event|PRIMARY|PRIMARY KEY|YES
            schedule_event_target|fk_schedule_event_target_child|FOREIGN KEY|YES
            schedule_event_target|fk_schedule_event_target_event|FOREIGN KEY|YES
            schedule_event_target|PRIMARY|PRIMARY KEY|YES
            swim_record|chk_swim_record_distance|CHECK|YES
            swim_record|chk_swim_record_elapsed|CHECK|YES
            swim_record|chk_swim_record_stroke|CHECK|YES
            swim_record|chk_swim_record_version|CHECK|YES
            swim_record|fk_swim_record_child|FOREIGN KEY|YES
            swim_record|fk_swim_record_creator|FOREIGN KEY|YES
            swim_record|PRIMARY|PRIMARY KEY|YES
            swim_record|uk_swim_record_child_date_event|UNIQUE|YES
            """.lines().toList();

    private static final List<String> EXPECTED_CHECK_METADATA = """
            account_invitation|chk_account_invitation_expiration|(`expires_at` > `created_at`)
            account_invitation|chk_account_invitation_terminal_state|((`accepted_at` is null) or (`revoked_at` is null))
            app_user|chk_app_user_invited_credentials|(((`role` = _utf8mb4'PARENT') and (`status` = _utf8mb4'INVITED') and (`login_id` is null) and (`password_hash` is null)) or (((`role` <> _utf8mb4'PARENT') or (`status` <> _utf8mb4'INVITED')) and (`login_id` is not null) and (`password_hash` is not null)))
            facility_closure|chk_facility_closure_name|((`name` = trim(`name`)) and (char_length(trim(`name`)) between 1 and 100))
            facility_closure|chk_facility_closure_source|(`source` in (_utf8mb4'OFFICIAL',_utf8mb4'CUSTOM'))
            facility_closure|chk_facility_closure_status|(`status` in (_utf8mb4'ACTIVE',_utf8mb4'INACTIVE'))
            facility_closure|chk_facility_closure_sync_source|(((`source` = _utf8mb4'OFFICIAL') and (`official_synced_at` is not null)) or ((`source` = _utf8mb4'CUSTOM') and (`official_synced_at` is null)))
            holiday_sync_state|chk_holiday_sync_state_failure_code|((`last_failure_code` is null) or (`last_failure_code` in (_utf8mb4'CONFIG_MISSING',_utf8mb4'NETWORK_ERROR',_utf8mb4'HTTP_ERROR',_utf8mb4'REMOTE_ERROR',_utf8mb4'INVALID_RESPONSE',_utf8mb4'INCOMPLETE_RESPONSE',_utf8mb4'STORAGE_ERROR',_utf8mb4'UNEXPECTED_ERROR')))
            holiday_sync_state|chk_holiday_sync_state_year|(`sync_year` between 1900 and 9999)
            interval_record|chk_interval_record_distance|(`distance_m` in (25,50,100,200))
            interval_record|chk_interval_record_repetitions|(`repetitions` between 1 and 20)
            interval_record|chk_interval_record_rounds|json_valid(`rounds_json`)
            interval_record|chk_interval_record_stroke|(`stroke` in (_utf8mb4'FREESTYLE',_utf8mb4'BACKSTROKE',_utf8mb4'BREASTSTROKE',_utf8mb4'BUTTERFLY',_utf8mb4'IM',_utf8mb4'FREESTYLE_KICK'))
            interval_record|chk_interval_record_student_order|(`student_order` between 0 and 999)
            interval_record|chk_interval_record_target_interval|((`target_interval_ms` between 1000 and 3599000) and ((`target_interval_ms` % 1000) = 0))
            interval_record_submission|chk_interval_submission_completed|(`completed` in (false,true))
            notice|chk_notice_audience|(`audience` in (_utf8mb4'ALL',_utf8mb4'SELECTED_CHILDREN'))
            notice|chk_notice_body|((`body` is null) or (char_length(`body`) between 1 and 10000))
            notice|chk_notice_image_count|(`image_count` between 0 and 5)
            notice|chk_notice_title|((`title` = trim(`title`)) and (char_length(`title`) between 1 and 100))
            notice|chk_notice_version|(`version` >= 0)
            notice_image|chk_notice_image_dimensions|((`width` between 1 and 2048) and (`height` between 1 and 2048))
            notice_image|chk_notice_image_format|(`format` in (_utf8mb4'image/jpeg',_utf8mb4'image/png'))
            notice_image|chk_notice_image_order|(`display_order` between 0 and 4)
            notice_image|chk_notice_image_size|(`size_bytes` > 0)
            page_view|chk_page_view_visit_no|(`visit_no` > 0)
            recurring_lesson|chk_recurring_lesson_date_range|((`end_date` is null) or (`start_date` <= `end_date`))
            recurring_lesson_attendance|chk_recurring_lesson_attendance_status|(`status` in (_utf8mb4'PRESENT',_utf8mb4'ABSENT'))
            recurring_lesson_conflict_guard|chk_recurring_lesson_conflict_guard_singleton|(`guard_id` = 1)
            recurring_lesson_occurrence|chk_recurring_lesson_occurrence_attendance_revision|(`attendance_revision` >= 0)
            recurring_lesson_occurrence|chk_recurring_lesson_occurrence_changed_time|(((`status` in (_utf8mb4'NORMAL',_utf8mb4'CANCELLED')) and (`changed_start_time` is null)) or ((`status` = _utf8mb4'TIME_CHANGED') and (`changed_start_time` is not null)))
            recurring_lesson_occurrence|chk_recurring_lesson_occurrence_status|(`status` in (_utf8mb4'NORMAL',_utf8mb4'CANCELLED',_utf8mb4'TIME_CHANGED'))
            recurring_lesson_participation|chk_recurring_lesson_participation_date_range|((`end_date` is null) or (`start_date` <= `end_date`))
            schedule_event|chk_schedule_event_status|(`status` in (_utf8mb4'ACTIVE',_utf8mb4'HIDDEN'))
            schedule_event|chk_schedule_event_target_scope|(`target_scope` in (_utf8mb4'ALL',_utf8mb4'SELECTED'))
            schedule_event|chk_schedule_event_title|((`title` = trim(`title`)) and (char_length(trim(`title`)) between 1 and 100))
            swim_record|chk_swim_record_distance|(`distance_m` in (25,50,100,200))
            swim_record|chk_swim_record_elapsed|((`elapsed_ms` > 0) and ((`elapsed_ms` % 10) = 0))
            swim_record|chk_swim_record_stroke|(`stroke` in (_utf8mb4'FREESTYLE',_utf8mb4'BACKSTROKE',_utf8mb4'BREASTSTROKE',_utf8mb4'BUTTERFLY',_utf8mb4'IM'))
            swim_record|chk_swim_record_version|(`version` >= 0)
            """.lines().toList();

    @Container
    static final MySQLContainer MYSQL =
            new MySQLContainer(DockerImageName.parse("mysql:8.4.11"));

    private DataSource dataSource;

    @BeforeEach
    void cleanSchema() {
        dataSource = new DriverManagerDataSource(
                MYSQL.getJdbcUrl(),
                MYSQL.getUsername(),
                MYSQL.getPassword()
        );
        Flyway.configure()
                .dataSource(dataSource)
                .cleanDisabled(false)
                .load()
                .clean();
    }

    @Test
    void emptyDatabaseCreatesExactCurrentTablesAndColumnsThroughV15() {
        // given: 애플리케이션 테이블이 하나도 없는 빈 MySQL 스키마
        Flyway flyway = latestFlyway();

        // when: 마이그레이션 V1부터 V15까지 실행
        flyway.migrate();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);

        // then: 공지 읽음 테이블을 포함한 최종 스키마와 마이그레이션 이력이 일치
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("15");
        assertThat(jdbcTemplate.queryForList("""
                SELECT version
                FROM flyway_schema_history
                WHERE success = 1
                  AND version IS NOT NULL
                ORDER BY installed_rank
                """, String.class)).containsExactly(
                "1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14", "15"
        );
        assertThat(readApplicationTables(jdbcTemplate))
                .containsExactlyElementsOf(EXPECTED_TABLES);
        assertThat(readApplicationColumns(jdbcTemplate))
                .containsExactlyElementsOf(expectedColumnNames());
        assertThat(readApplicationColumns(jdbcTemplate)).hasSize(152);
    }

    @Test
    void everyApplicationTableAndColumnHasNonBlankComment() {
        // given: V15까지 적용한 MySQL 데이터베이스
        latestFlyway().migrate();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);

        // when: 애플리케이션 테이블과 컬럼 중 설명이 비어 있는 항목을 조회
        List<String> tablesWithoutComment = jdbcTemplate.queryForList("""
                SELECT table_name
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_name <> 'flyway_schema_history'
                  AND TRIM(COALESCE(table_comment, '')) = ''
                ORDER BY table_name
                """, String.class);
        List<String> columnsWithoutComment = jdbcTemplate.queryForList("""
                SELECT CONCAT(table_name, '.', column_name)
                FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name <> 'flyway_schema_history'
                  AND TRIM(COALESCE(column_comment, '')) = ''
                ORDER BY table_name, ordinal_position
                """, String.class);

        // then: 23개 테이블과 152개 컬럼 모두에 설명이 있음
        assertThat(readApplicationTables(jdbcTemplate)).hasSize(23);
        assertThat(readApplicationColumns(jdbcTemplate)).hasSize(152);
        assertThat(tablesWithoutComment).isEmpty();
        assertThat(columnsWithoutComment).isEmpty();
    }

    @Test
    void currentSchemaKeepsExactMetadataAndGuardSeed() {
        // given: V15까지 적용한 MySQL 데이터베이스
        latestFlyway().migrate();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);

        // when: 저장 설정·컬럼·제약조건·인덱스·FK 연결 규칙과 잠금 행을 조회
        List<String> storageSummary = jdbcTemplate.queryForList("""
                SELECT CONCAT(engine, ':', table_collation, ':', COUNT(*))
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_type = 'BASE TABLE'
                  AND table_name <> 'flyway_schema_history'
                GROUP BY engine, table_collation
                """, String.class);
        List<String> indexes = jdbcTemplate.queryForList("""
                SELECT CONCAT(
                    table_name, ':', index_name, ':',
                    IF(non_unique = 0, 'UNIQUE', 'NON_UNIQUE'), ':',
                    GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ',')
                )
                FROM information_schema.statistics
                WHERE table_schema = DATABASE()
                  AND table_name <> 'flyway_schema_history'
                GROUP BY table_name, index_name, non_unique
                """, String.class);
        List<String> foreignKeys = jdbcTemplate.queryForList("""
                SELECT CONCAT(
                    rc.constraint_name, ':', kcu.table_name, '(',
                    GROUP_CONCAT(kcu.column_name ORDER BY kcu.ordinal_position SEPARATOR ','),
                    ')->', kcu.referenced_table_name, '(',
                    GROUP_CONCAT(kcu.referenced_column_name ORDER BY kcu.ordinal_position SEPARATOR ','),
                    '):', rc.match_option, ':', rc.update_rule, ':', rc.delete_rule
                )
                FROM information_schema.referential_constraints rc
                JOIN information_schema.key_column_usage kcu
                  ON kcu.constraint_schema = rc.constraint_schema
                 AND kcu.constraint_name = rc.constraint_name
                 AND kcu.table_name = rc.table_name
                WHERE rc.constraint_schema = DATABASE()
                GROUP BY rc.constraint_name, kcu.table_name, kcu.referenced_table_name,
                         rc.match_option, rc.update_rule, rc.delete_rule
                """, String.class);
        List<Integer> guardIds = jdbcTemplate.queryForList("""
                SELECT guard_id
                FROM recurring_lesson_conflict_guard
                ORDER BY guard_id
                """, Integer.class);
        List<String> columnMetadataSnapshot = jdbcTemplate.queryForList("""
                SELECT CONCAT_WS(
                    '|', table_name, LPAD(ordinal_position, 2, '0'), column_name,
                    column_type, is_nullable, COALESCE(CAST(column_default AS CHAR), '<NULL>'),
                    extra, COALESCE(character_set_name, '<NULL>'),
                    COALESCE(collation_name, '<NULL>')
                )
                FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name <> 'flyway_schema_history'
                ORDER BY table_name, ordinal_position
                """, String.class);
        List<String> constraintMetadataSnapshot = jdbcTemplate.queryForList("""
                SELECT CONCAT_WS(
                    '|', table_name, constraint_name, constraint_type, enforced
                )
                FROM information_schema.table_constraints
                WHERE constraint_schema = DATABASE()
                  AND table_name <> 'flyway_schema_history'
                ORDER BY table_name, constraint_type, constraint_name
                """, String.class);
        List<String> checkMetadataSnapshot = jdbcTemplate.queryForList("""
                SELECT CONCAT_WS(
                    '|', tc.table_name, tc.constraint_name, cc.check_clause
                )
                FROM information_schema.table_constraints tc
                JOIN information_schema.check_constraints cc
                  ON cc.constraint_schema = tc.constraint_schema
                 AND cc.constraint_name = tc.constraint_name
                WHERE tc.constraint_schema = DATABASE()
                  AND tc.constraint_type = 'CHECK'
                ORDER BY tc.table_name, tc.constraint_name
                """, String.class).stream()
                .map(value -> value.replace("\\", ""))
                .toList();

        // then: 공지 읽음을 포함한 최종 컬럼·제약·인덱스와 잠금 행이 기대값과 일치
        assertThat(storageSummary)
                .containsExactly("InnoDB:utf8mb4_0900_ai_ci:23");
        assertThat(columnMetadataSnapshot)
                .containsExactlyElementsOf(EXPECTED_COLUMN_METADATA);
        assertThat(constraintMetadataSnapshot)
                .containsExactlyElementsOf(EXPECTED_CONSTRAINT_METADATA);
        assertThat(checkMetadataSnapshot)
                .containsExactlyElementsOf(EXPECTED_CHECK_METADATA);
        assertThat(indexes).hasSize(61);
        assertThat(indexes).containsExactlyInAnyOrderElementsOf(EXPECTED_INDEXES);
        assertThat(foreignKeys).containsExactlyInAnyOrderElementsOf(EXPECTED_FOREIGN_KEYS);
        assertThat(guardIds).containsExactly(1);
    }

    @Test
    void upgradingV14PreservesNoticesWithoutMarkingThemAsNew() {
        // given: V14에서 이미 게시한 공지
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .target("14").load().migrate();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.update("""
                INSERT INTO notice (id, title, body, audience, created_at, updated_at)
                VALUES (901, '기존 공지', '본문', 'ALL', '2026-09-01 00:00:00', '2026-09-01 00:00:00')
                """);

        // when: 읽음 상태를 추가하는 V15를 적용
        latestFlyway().migrate();

        // then: 기존 공지는 유지하고 새 공지 표시 대상에서 제외함
        assertThat(jdbcTemplate.queryForMap("SELECT title, body, show_as_new FROM notice WHERE id = 901"))
                .containsEntry("title", "기존 공지").containsEntry("body", "본문");
        assertThat(jdbcTemplate.queryForObject("SELECT show_as_new FROM notice WHERE id = 901", Boolean.class))
                .isFalse();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM parent_notice_read", Long.class)).isZero();
    }

    @Test
    void upgradingV9PreservesExistingNoticeAndInitializesEmptyImageCount() {
        // given: V9 스키마에서 이미지 없이 이미 게시된 제목·본문·버전이 있는 공지
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                .target("9").load().migrate();
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        jdbcTemplate.update("""
                INSERT INTO notice (id, version, title, body, audience, created_at, updated_at)
                VALUES (901, 3, '기존 공지', '업그레이드 전 본문', 'ALL',
                        '2026-09-01 00:00:00', '2026-09-02 00:00:00')
                """);

        // when: 사진 기능 V10을 포함한 최신 마이그레이션을 기존 데이터베이스에 적용
        latestFlyway().migrate();

        // then: 기존 본문과 버전을 보존하고 사진 수를 0으로 초기화하며 사진·삭제 대기는 비어 있음
        assertThat(jdbcTemplate.queryForMap(
                "SELECT title, body, version, image_count FROM notice WHERE id = 901"))
                .containsEntry("title", "기존 공지")
                .containsEntry("body", "업그레이드 전 본문")
                .containsEntry("version", 3L)
                .containsEntry("image_count", 0);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM notice_image", Long.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM notice_image_deletion", Long.class)).isZero();
    }

    private Flyway latestFlyway() {
        return Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load();
    }

    private List<String> readApplicationTables(JdbcTemplate jdbcTemplate) {
        return jdbcTemplate.queryForList("""
                SELECT table_name
                FROM information_schema.tables
                WHERE table_schema = DATABASE()
                  AND table_type = 'BASE TABLE'
                  AND table_name <> 'flyway_schema_history'
                ORDER BY table_name
                """, String.class);
    }

    private List<String> readApplicationColumns(JdbcTemplate jdbcTemplate) {
        return jdbcTemplate.queryForList("""
                SELECT CONCAT(table_name, '.', column_name)
                FROM information_schema.columns
                WHERE table_schema = DATABASE()
                  AND table_name <> 'flyway_schema_history'
                ORDER BY table_name, ordinal_position
                """, String.class);
    }

    private List<String> expectedColumnNames() {
        return EXPECTED_COLUMN_METADATA.stream()
                .map(column -> column.split("\\|", 4))
                .map(parts -> parts[0] + "." + parts[2])
                .toList();
    }
}
