CREATE TABLE native_mutation_lease (
 id INT PRIMARY KEY, owner_id VARCHAR(64), lease_token VARCHAR(64), lease_until TIMESTAMP(6), CHECK (id=1)
) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
INSERT INTO native_mutation_lease(id) VALUES(1);
