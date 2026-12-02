DROP TABLE IF EXISTS wellness_schema.rest_sessions;
DROP TABLE IF EXISTS wellness_schema.sleep_goals;
DROP SCHEMA IF EXISTS wellness_schema;

ALTER TABLE commute_incident_schema.safety_incidents ADD COLUMN severity VARCHAR(64) NOT NULL DEFAULT 'MEDIUM';
ALTER TABLE commute_incident_schema.safety_incidents ADD COLUMN latitude DOUBLE PRECISION;
ALTER TABLE commute_incident_schema.safety_incidents ADD COLUMN longitude DOUBLE PRECISION;
ALTER TABLE commute_incident_schema.safety_incidents ADD COLUMN police_dispatched BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE commute_incident_schema.safety_incidents ADD COLUMN notified_police_station VARCHAR(512);
ALTER TABLE commute_incident_schema.safety_incidents ADD COLUMN police_distance_km DOUBLE PRECISION;

ALTER TABLE commute_incident_schema.safety_incidents ADD CONSTRAINT valid_incident_severity CHECK (severity IN ('LOW', 'MEDIUM', 'CRITICAL'));
