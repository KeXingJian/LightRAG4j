CREATE TABLE IF NOT EXISTS documents (
    id VARCHAR(36) NOT NULL,
    file_name VARCHAR(255) NOT NULL,
    original_name VARCHAR(255) NOT NULL,
    content_type VARCHAR(255) NOT NULL,
    file_size BIGINT NOT NULL,
    minio_path VARCHAR(500) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'UPLOADED',
    chunk_count INTEGER,
    error_message TEXT,
    created_at TIMESTAMP NOT NULL DEFAULT NOW(),
    processed_at TIMESTAMP,
    CONSTRAINT pk_documents PRIMARY KEY (id)
);

CREATE TABLE IF NOT EXISTS messages (
                                        id VARCHAR(36) NOT NULL,
                                        question TEXT NOT NULL,
                                        answer TEXT,
                                        mode VARCHAR(20),
                                        status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
                                        error_message TEXT,
                                        created_at TIMESTAMP NOT NULL DEFAULT NOW(),
                                        CONSTRAINT pk_messages PRIMARY KEY (id)
);


