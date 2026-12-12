-- A shared user is one account that many people sign in to, such as a demo
-- garden's. Whoever is signed in to it cannot change its email, password,
-- language or role, so nobody can shut the others out.
--
-- No `begin transaction` / `commit`: migrate.clj/apply-one! wraps every
-- migration in one.

ALTER TABLE "user" ADD COLUMN shared integer not null default 0
  CHECK (shared in (0, 1));
