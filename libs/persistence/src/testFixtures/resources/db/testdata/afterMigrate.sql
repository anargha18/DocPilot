-- Test data only (persistence test fixtures; never on the production classpath).
-- Flyway runs this callback after every migrate. It creates the owner of DomainFixtures documents so they satisfy
-- documents.owner_id -> users.id. The account cannot log in (disabled, unusable hash).
INSERT INTO users (id, email, password_hash, display_name, role, enabled)
VALUES ('00000000-0000-0000-0000-0000000000f1', 'fixture-owner@docpilot.test', '{bcrypt}!fixture', 'Fixture owner',
        'USER', FALSE)
ON CONFLICT (id) DO NOTHING;
