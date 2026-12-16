"""
Routers — API route modules.
"""

from app.routers import flight, health, ml, optimize, pricing_router, recommend, search

# Import rag router from app/rag/router.py
try:
    from app.rag.router import router as rag_router
except ImportError:
    rag_router = None
