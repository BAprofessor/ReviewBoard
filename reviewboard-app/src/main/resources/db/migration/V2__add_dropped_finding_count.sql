ALTER TABLE review_task
    ADD COLUMN dropped_finding_count INT NOT NULL DEFAULT 0 COMMENT 'S3证据校验丢弃的低优幻觉数量';
