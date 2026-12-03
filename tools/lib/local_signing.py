"""Locations of this project's external private inputs; never load other projects."""
from pathlib import Path
import os


def secret_directory(env=None):
    env = os.environ if env is None else env
    default = Path(env.get('DEV_SECRETS_HOME', Path.home() / 'dev-secrets')) / '404reader'
    return Path(env.get('READER_SECRETS_DIR', default)).expanduser().resolve()


def signing_environment(env=None):
    env = dict(os.environ if env is None else env)
    directory = secret_directory(env)
    env.setdefault('READER_SIGNING_STOREFILE', str(directory / '404reader.p12'))
    env.setdefault('READER_SIGNING_PROPERTIES', str(directory / 'signing.properties'))
    return env
