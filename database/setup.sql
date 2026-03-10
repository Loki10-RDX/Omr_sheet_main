-- ============================================================
--  Professional OMR Scanner Database Schema
--  MySQL 5.7+
-- ============================================================

CREATE DATABASE IF NOT EXISTS omr_db
  CHARACTER SET utf8mb4
  COLLATE utf8mb4_unicode_ci;

USE omr_db;

-- ---------------------------------------------------------------
-- Stores answer keys for each exam
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS answer_keys (
    id          INT AUTO_INCREMENT PRIMARY KEY,
    exam_id     VARCHAR(100) NOT NULL UNIQUE,
    subject     VARCHAR(200),
    answers     JSON         NOT NULL   COMMENT 'e.g. {"1":"A","2":"B",...}',
    total_questions INT DEFAULT 0,
    created_at  TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);

-- ---------------------------------------------------------------
-- Stores one row per scanned OMR sheet
-- ---------------------------------------------------------------
CREATE TABLE IF NOT EXISTS omr_results (
    id              INT AUTO_INCREMENT PRIMARY KEY,
    register_no     VARCHAR(50)  NOT NULL,
    exam_id         VARCHAR(100),
    answers         JSON         COMMENT 'Student answers: {"1":"A","2":"","3":"B",...}',
    detailed_results JSON        COMMENT 'Per-question: {"1":{"student_answer":"A","correct_answer":"A","mark":1},...}',
    score           INT DEFAULT 0,
    total_questions INT DEFAULT 0,
    total_correct   INT DEFAULT 0,
    total_wrong     INT DEFAULT 0,
    unattempted     INT DEFAULT 0,
    scanned_at      TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    FOREIGN KEY (exam_id) REFERENCES answer_keys(exam_id)
        ON DELETE SET NULL
        ON UPDATE CASCADE
);

-- Indexes for fast lookup
CREATE INDEX IF NOT EXISTS idx_register_no ON omr_results(register_no);
CREATE INDEX IF NOT EXISTS idx_exam_id     ON omr_results(exam_id);

-- ---------------------------------------------------------------
-- Sample answer key (remove in production)
-- ---------------------------------------------------------------
INSERT IGNORE INTO answer_keys (exam_id, subject, answers, total_questions) VALUES (
    'EXAM001',
    'Engineering Mathematics',
    '{"1":"A","2":"B","3":"C","4":"D","5":"A","6":"B","7":"C","8":"D","9":"A","10":"B"}',
    10
);
