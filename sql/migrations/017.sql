ALTER TABLE asset_sort ADD COLUMN hidden TEXT;

UPDATE asset_sort SET mode = 'DEFAULT' WHERE mode = 'NAME';

UPDATE asset_sort SET mode = 'BALANCE' WHERE mode = 'VALUE';
