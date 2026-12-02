ALTER TABLE argocd_connections ADD COLUMN auth_type TEXT NOT NULL DEFAULT 'TOKEN';
ALTER TABLE argocd_connections ADD COLUMN username TEXT;
ALTER TABLE argocd_connections ADD COLUMN encrypted_password TEXT;
