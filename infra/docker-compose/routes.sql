-- Repeatable seed for a fresh FlyBook showcase database.
INSERT IGNORE INTO routes (from_code,to_code,enabled,priority,source) VALUES
  ('PEK','SHA',1,100,'INTERVIEW'),('SHA','PEK',1,90,'INTERVIEW'),
  ('PEK','CAN',1,80,'INTERVIEW'),('CAN','PEK',1,70,'INTERVIEW'),
  ('SHA','CAN',1,60,'INTERVIEW'),('CAN','SHA',1,50,'INTERVIEW'),
  ('PEK','CTU',1,40,'INTERVIEW'),('CTU','PEK',1,30,'INTERVIEW');
