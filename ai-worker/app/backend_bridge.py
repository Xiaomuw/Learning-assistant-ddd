from __future__ import annotations

import sys
from pathlib import Path


def ensure_backend_on_path() -> Path | None:
    current = Path(__file__).resolve()
    candidates = [
        current.parents[2] / "backend",
        current.parents[1] / "backend",
        Path("/app/backend"),
    ]
    for backend_root in candidates:
        if not backend_root.exists():
            continue
        if str(backend_root) not in sys.path:
            sys.path.insert(0, str(backend_root))
        backend_app = backend_root / "app"
        app_package = sys.modules.get("app")
        app_package_path = getattr(app_package, "__path__", None)
        if app_package_path is not None and backend_app.exists() and str(backend_app) not in list(app_package_path):
            app_package_path.append(str(backend_app))
        return backend_root
    return None
