"""Version-bound protocol profiles; only the authenticated delivery worker fetches them."""
import hashlib,re
from .contract_usage import FIXED
PROTOCOLS={'MODEL','HTTP','OCR','MCP_STREAMABLE_HTTP'} | FIXED
def validate(value):
    if not isinstance(value,dict) or set(value)!={'schemaVersion','configurationDigest','items'} or type(value['schemaVersion']) is not int or value['schemaVersion']!=1 or not isinstance(value['items'],list) or len(value['items'])>4096:
        raise ValueError('Invalid capture profile snapshot')
    rows=[];rules={}
    for item in value['items']:
        if not isinstance(item,dict) or set(item)!={'interfaceId','revisionId','protocol'} or any(not isinstance(item[k],str) or not re.fullmatch(r'[A-Za-z][A-Za-z0-9_-]{0,63}',item[k]) for k in ['interfaceId','revisionId']) or item['protocol'] not in PROTOCOLS:
            raise ValueError('Invalid capture profile declaration')
        key=(item['interfaceId'],item['revisionId'])
        if key in rules:raise ValueError('Duplicate capture profile')
        rules[key]=2 if item['protocol']=='MODEL' else item['protocol'];rows.append(':'.join([*key,item['protocol']]))
    canonical='capture-profiles-v1\n'+'\n'.join(sorted(rows));digest=hashlib.sha256(canonical.encode()).hexdigest()
    if value['configurationDigest']!=digest:raise ValueError('Profile digest mismatch')
    return rules
