-- 开发环境测试账户与初始账单，由 application-dev.yml 在启动时加载。
-- 生产环境不加载本文件。
-- 以下所有测试账户的密码均为 123456（BCrypt 密文）。

INSERT INTO sys_user (username, password, nickname)
SELECT 'test1', '$2a$10$o21.EovWYLNg7JF5fa6bIeV.AlNMyldr4xNoUSNbQ/veO1FFt6GM6', '测试1' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM sys_user WHERE username = 'test1');

INSERT INTO sys_user (username, password, nickname)
SELECT 'test2', '$2a$10$o21.EovWYLNg7JF5fa6bIeV.AlNMyldr4xNoUSNbQ/veO1FFt6GM6', '测试2' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM sys_user WHERE username = 'test2');

INSERT INTO sys_user (username, password, nickname)
SELECT 'test3', '$2a$10$o21.EovWYLNg7JF5fa6bIeV.AlNMyldr4xNoUSNbQ/veO1FFt6GM6', '测试3' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM sys_user WHERE username = 'test3');

INSERT INTO sys_user (username, password, nickname)
SELECT 'test4', '$2a$10$o21.EovWYLNg7JF5fa6bIeV.AlNMyldr4xNoUSNbQ/veO1FFt6GM6', '测试4' FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM sys_user WHERE username = 'test4');

INSERT INTO bill (user_id, category_id, type, amount, bill_time, remark, source)
SELECT u.id, c.id, 1, 30.00, '2026-12-21', '午饭和咖啡', 2
FROM sys_user u
JOIN category c ON c.user_id IS NULL AND c.name = '餐饮' AND c.type = 1
WHERE u.username = 'test1'
  AND NOT EXISTS (
      SELECT 1 FROM bill b
      WHERE b.user_id = u.id AND b.remark = '午饭和咖啡' AND b.bill_time = '2026-12-21' AND b.deleted = 0
  );

INSERT INTO bill (user_id, category_id, type, amount, bill_time, remark, source)
SELECT u.id, c.id, 1, 28.00, '2026-12-21', '午饭', 2
FROM sys_user u
JOIN category c ON c.user_id IS NULL AND c.name = '餐饮' AND c.type = 1
WHERE u.username = 'test2'
  AND NOT EXISTS (
      SELECT 1 FROM bill b
      WHERE b.user_id = u.id AND b.remark = '午饭' AND b.bill_time = '2026-12-21' AND b.deleted = 0
  );

INSERT INTO bill (user_id, category_id, type, amount, bill_time, remark, source)
SELECT u.id, c.id, 1, 12.50, '2026-12-22', '地铁', 1
FROM sys_user u
JOIN category c ON c.user_id IS NULL AND c.name = '交通' AND c.type = 1
WHERE u.username = 'test2'
  AND NOT EXISTS (
      SELECT 1 FROM bill b
      WHERE b.user_id = u.id AND b.remark = '地铁' AND b.bill_time = '2026-12-22' AND b.deleted = 0
  );

INSERT INTO bill (user_id, category_id, type, amount, bill_time, remark, source)
SELECT u.id, c.id, 1, 28.00, '2026-12-21', '午饭', 2
FROM sys_user u
JOIN category c ON c.user_id IS NULL AND c.name = '餐饮' AND c.type = 1
WHERE u.username = 'test3'
  AND NOT EXISTS (
      SELECT 1 FROM bill b
      WHERE b.user_id = u.id AND b.remark = '午饭' AND b.bill_time = '2026-12-21' AND b.deleted = 0
  );
