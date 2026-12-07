CREATE TABLE IF NOT EXISTS atlas_entity (id VARCHAR(36) PRIMARY KEY, name VARCHAR(200) NOT NULL, type VARCHAR(40) NOT NULL, description VARCHAR(4000) NOT NULL, url VARCHAR(2000) NOT NULL, created_at VARCHAR(50) NOT NULL);
CREATE TABLE IF NOT EXISTS atlas_field (id VARCHAR(36) PRIMARY KEY, name VARCHAR(100) NOT NULL, type VARCHAR(30) NOT NULL, choices VARCHAR(8000) NOT NULL, min_value DOUBLE NOT NULL, max_value DOUBLE NOT NULL);
CREATE TABLE IF NOT EXISTS atlas_assessment (id VARCHAR(36) PRIMARY KEY, entity_id VARCHAR(36) NOT NULL REFERENCES atlas_entity(id), values_json VARCHAR(100000) NOT NULL, notes VARCHAR(8000) NOT NULL, created_at VARCHAR(50) NOT NULL);
CREATE TABLE IF NOT EXISTS atlas_link (id VARCHAR(36) PRIMARY KEY, from_id VARCHAR(36) NOT NULL REFERENCES atlas_entity(id), to_id VARCHAR(36) NOT NULL REFERENCES atlas_entity(id), relation VARCHAR(100) NOT NULL, source_url VARCHAR(2000) NOT NULL, evidence VARCHAR(8000) NOT NULL, occurred VARCHAR(100) NOT NULL, created_at VARCHAR(50) NOT NULL);
CREATE TABLE IF NOT EXISTS atlas_suggestion (id VARCHAR(36) PRIMARY KEY, from_name VARCHAR(200) NOT NULL, to_name VARCHAR(200) NOT NULL, relation VARCHAR(100) NOT NULL, evidence VARCHAR(8000) NOT NULL, source_url VARCHAR(2000) NOT NULL, occurred VARCHAR(100) NOT NULL, status VARCHAR(20) NOT NULL, created_at VARCHAR(50) NOT NULL);

-- Additive and repeatable upgrade for existing local databases.
ALTER TABLE atlas_entity ADD COLUMN IF NOT EXISTS roles_json VARCHAR(8000) DEFAULT '[]' NOT NULL;
ALTER TABLE atlas_entity ADD COLUMN IF NOT EXISTS map_label VARCHAR(100) DEFAULT '' NOT NULL;
ALTER TABLE atlas_entity ADD COLUMN IF NOT EXISTS map_labels_json VARCHAR(4000) DEFAULT '[]' NOT NULL;
CREATE TABLE IF NOT EXISTS atlas_map_position (
 owner_key VARCHAR(64) NOT NULL,
 entity_id VARCHAR(36) NOT NULL REFERENCES atlas_entity(id) ON DELETE CASCADE,
 x INTEGER NOT NULL,
 y INTEGER NOT NULL,
 PRIMARY KEY(owner_key,entity_id)
);
CREATE TABLE IF NOT EXISTS atlas_photo (entity_id VARCHAR(36) PRIMARY KEY REFERENCES atlas_entity(id), image_bytes VARBINARY(2097152) NOT NULL, version VARCHAR(36) NOT NULL);
-- Upgrade single-photo entities to galleries without discarding their photo.
CREATE TABLE IF NOT EXISTS atlas_entity_photo (id VARCHAR(36) PRIMARY KEY, entity_id VARCHAR(36) NOT NULL REFERENCES atlas_entity(id), image_bytes VARBINARY(2097152) NOT NULL, created_at VARCHAR(50) NOT NULL);
ALTER TABLE atlas_entity ADD COLUMN IF NOT EXISTS cover_photo_id VARCHAR(36) DEFAULT '' NOT NULL;
INSERT INTO atlas_entity_photo (id,entity_id,image_bytes,created_at) SELECT p.version,p.entity_id,p.image_bytes,CAST(CURRENT_TIMESTAMP AS VARCHAR) FROM atlas_photo p WHERE NOT EXISTS (SELECT 1 FROM atlas_entity_photo g WHERE g.id=p.version);
UPDATE atlas_entity e SET cover_photo_id=(SELECT p.version FROM atlas_photo p WHERE p.entity_id=e.id) WHERE cover_photo_id='' AND EXISTS (SELECT 1 FROM atlas_photo p WHERE p.entity_id=e.id);
DELETE FROM atlas_photo;
CREATE INDEX IF NOT EXISTS atlas_entity_photo_entity ON atlas_entity_photo(entity_id,created_at);

CREATE TABLE IF NOT EXISTS atlas_resource (
 resource_type VARCHAR(20) NOT NULL, resource_id VARCHAR(36) NOT NULL,
 owner_key VARCHAR(64) NOT NULL, PRIMARY KEY(resource_type,resource_id)
);
CREATE TABLE IF NOT EXISTS atlas_group (
 id VARCHAR(36) PRIMARY KEY, name VARCHAR(100) NOT NULL,
 owner_key VARCHAR(64) NOT NULL, created_at VARCHAR(50) NOT NULL
);
CREATE TABLE IF NOT EXISTS atlas_group_member (
 group_id VARCHAR(36) NOT NULL REFERENCES atlas_group(id),
 member_key VARCHAR(64) NOT NULL, member_subject VARCHAR(300) NOT NULL,
 PRIMARY KEY(group_id,member_key)
);
CREATE TABLE IF NOT EXISTS atlas_share (
 id VARCHAR(36) PRIMARY KEY, resource_type VARCHAR(20) NOT NULL,
 resource_id VARCHAR(36) NOT NULL, grantee_type VARCHAR(10) NOT NULL,
 grantee_id VARCHAR(300) NOT NULL, grantee_label VARCHAR(300) NOT NULL,
 permission VARCHAR(10) NOT NULL,
 UNIQUE(resource_type,resource_id,grantee_type,grantee_id),
 FOREIGN KEY(resource_type,resource_id) REFERENCES atlas_resource(resource_type,resource_id)
);

CREATE TABLE IF NOT EXISTS atlas_collection (
 id VARCHAR(36) PRIMARY KEY, owner_key VARCHAR(64) NOT NULL,
 name VARCHAR(100) NOT NULL, name_key VARCHAR(300) NOT NULL,
 created_at VARCHAR(50) NOT NULL, UNIQUE(owner_key,name_key)
);
CREATE TABLE IF NOT EXISTS atlas_collection_entity (
 collection_id VARCHAR(36) NOT NULL REFERENCES atlas_collection(id),
 entity_id VARCHAR(36) NOT NULL REFERENCES atlas_entity(id),
 PRIMARY KEY(collection_id,entity_id)
);

ALTER TABLE atlas_link ALTER COLUMN to_id DROP NOT NULL;
ALTER TABLE atlas_link ALTER COLUMN from_id DROP NOT NULL;
ALTER TABLE atlas_link ADD COLUMN IF NOT EXISTS from_collection_id VARCHAR(36);
ALTER TABLE atlas_link ADD CONSTRAINT IF NOT EXISTS atlas_link_collection_source
 FOREIGN KEY(from_collection_id) REFERENCES atlas_collection(id);
ALTER TABLE atlas_link ADD CONSTRAINT IF NOT EXISTS atlas_link_one_source CHECK (
 (from_id IS NOT NULL AND from_collection_id IS NULL) OR
 (from_id IS NULL AND from_collection_id IS NOT NULL)
);
ALTER TABLE atlas_link ADD COLUMN IF NOT EXISTS to_collection_id VARCHAR(36);
ALTER TABLE atlas_link ADD CONSTRAINT IF NOT EXISTS atlas_link_collection_target
 FOREIGN KEY(to_collection_id) REFERENCES atlas_collection(id);
ALTER TABLE atlas_link ADD CONSTRAINT IF NOT EXISTS atlas_link_one_target CHECK (
 (to_id IS NOT NULL AND to_collection_id IS NULL) OR
 (to_id IS NULL AND to_collection_id IS NOT NULL)
);
ALTER TABLE atlas_collection ADD COLUMN IF NOT EXISTS map_level INTEGER;
ALTER TABLE atlas_collection ADD COLUMN IF NOT EXISTS map_order INTEGER;
ALTER TABLE atlas_entity ADD COLUMN IF NOT EXISTS map_order INTEGER;
ALTER TABLE atlas_entity ADD COLUMN IF NOT EXISTS map_level INTEGER;
ALTER TABLE atlas_link ADD COLUMN IF NOT EXISTS from_anchor VARCHAR(10) DEFAULT 'AUTO' NOT NULL;
ALTER TABLE atlas_link ADD COLUMN IF NOT EXISTS to_anchor VARCHAR(10) DEFAULT 'AUTO' NOT NULL;
