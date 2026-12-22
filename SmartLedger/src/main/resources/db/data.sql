INSERT INTO category (user_id, name, type, icon, color, sort, preset)
SELECT NULL, '餐饮', 1, '🍜', '#f97316', 1, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM category WHERE user_id IS NULL AND name = '餐饮' AND type = 1);

INSERT INTO category (user_id, name, type, icon, color, sort, preset)
SELECT NULL, '交通', 1, '🚇', '#3b82f6', 2, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM category WHERE user_id IS NULL AND name = '交通' AND type = 1);

INSERT INTO category (user_id, name, type, icon, color, sort, preset)
SELECT NULL, '购物', 1, '🛍️', '#ec4899', 3, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM category WHERE user_id IS NULL AND name = '购物' AND type = 1);

INSERT INTO category (user_id, name, type, icon, color, sort, preset)
SELECT NULL, '居住', 1, '🏠', '#8b5cf6', 4, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM category WHERE user_id IS NULL AND name = '居住' AND type = 1);

INSERT INTO category (user_id, name, type, icon, color, sort, preset)
SELECT NULL, '娱乐', 1, '🎮', '#14b8a6', 5, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM category WHERE user_id IS NULL AND name = '娱乐' AND type = 1);

INSERT INTO category (user_id, name, type, icon, color, sort, preset)
SELECT NULL, '医疗', 1, '💊', '#ef4444', 6, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM category WHERE user_id IS NULL AND name = '医疗' AND type = 1);

INSERT INTO category (user_id, name, type, icon, color, sort, preset)
SELECT NULL, '其他', 1, '📦', '#94a3b8', 7, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM category WHERE user_id IS NULL AND name = '其他' AND type = 1);

INSERT INTO category (user_id, name, type, icon, color, sort, preset)
SELECT NULL, '工资', 2, '💰', '#22c55e', 1, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM category WHERE user_id IS NULL AND name = '工资' AND type = 2);

INSERT INTO category (user_id, name, type, icon, color, sort, preset)
SELECT NULL, '奖金', 2, '🎁', '#f59e0b', 2, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM category WHERE user_id IS NULL AND name = '奖金' AND type = 2);

INSERT INTO category (user_id, name, type, icon, color, sort, preset)
SELECT NULL, '兼职', 2, '💼', '#06b6d4', 3, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM category WHERE user_id IS NULL AND name = '兼职' AND type = 2);

INSERT INTO category (user_id, name, type, icon, color, sort, preset)
SELECT NULL, '理财', 2, '📈', '#6366f1', 4, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM category WHERE user_id IS NULL AND name = '理财' AND type = 2);

INSERT INTO category (user_id, name, type, icon, color, sort, preset)
SELECT NULL, '其他收入', 2, '✨', '#84cc16', 5, 1 FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM category WHERE user_id IS NULL AND name = '其他收入' AND type = 2);
