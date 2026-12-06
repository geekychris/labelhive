-- CS-277: before local sign-in existed, the debug profile's demo seed created accounts
-- (demo/demo as admin, alice/bob/carol) with BCrypt hashes of trivial passwords. Local login
-- would now accept them. No real local accounts existed before this release, so disable
-- every stored password; people sign in via OIDC, or an admin sets a new local password.
UPDATE app_user SET password_hash = '!pre-local-login' WHERE password_hash IS NOT NULL AND password_hash NOT LIKE '!%';
