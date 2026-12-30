(use-package mcp
  :ensure t
  :after gptel
  :custom (mcp-hub-servers
           '(("prompt-backup" . (:url "http://localhost:18080/mcp"))))
  :config (require 'mcp-hub)
  :hook (after-init . mcp-hub-start-all-server))

(require 'gptel-integrations)
