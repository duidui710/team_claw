"""Runtime allowlist shared by collector packaging and source-bound acceptance."""
COLLECTOR_RUNTIME_FILES = tuple('collector/' + name for name in (
    'service.py', 'raw_batches.py', 'usage.py', 'profiles.py', 'contract_usage.py',
    'spool.py', 'raw_wire.py', 'shared_storage.py', 'process_inbox.py', '__init__.py', 'requirements.txt',
))
