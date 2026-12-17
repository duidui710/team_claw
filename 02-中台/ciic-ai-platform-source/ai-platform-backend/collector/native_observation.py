"""Adapt trusted native access records or authoritative MCP tool receipts to terminal facts.

Never feed this adapter records from public request handlers. Each binding is an explicit,
operator-approved metadata-only owner. Complete archive routes remain on their current owner.
"""
import datetime as dt
import hashlib
import json
import re
from dataclasses import dataclass, field
from types import MappingProxyType

ID = re.compile(r"[A-Za-z0-9_-]{1,64}")
TAG = re.compile(r"[A-Za-z0-9_.:-]{1,128}")
MODEL = re.compile(r"[A-Za-z0-9_.:/-]{1,128}")
MAX_INT = 9_000_000_000_000_000
OUTCOME = {"RESULT":"SUCCEEDED", "TOOL_ERROR":"UPSTREAM_ERROR", "RPC_ERROR":"UPSTREAM_ERROR",
           "CANCELLED":"CANCELLED", "INCOMPLETE":"INCOMPLETE"}


def text(value, pattern):
    return value if isinstance(value,str) and pattern.fullmatch(value) else None


def number(value, maximum=MAX_INT):
    if isinstance(value, str) and re.fullmatch(r"[0-9]{1,16}",value):
        value=int(value)
    return value if type(value) is int and 0 <= value <= maximum else None


def parse_time(value, *, allow_future=False):
    if not isinstance(value,str) or len(value)>40:
        raise ValueError("invalid timestamp")
    try:
        stamp=dt.datetime.fromisoformat(value)
        if stamp.tzinfo is None or stamp.year<1970:
            raise ValueError()
        stamp=stamp.astimezone(dt.UTC)
        if not allow_future and stamp>dt.datetime.now(dt.UTC)+dt.timedelta(minutes=1):
            raise ValueError()
        return stamp
    except (ValueError,OverflowError):
        raise ValueError("invalid timestamp") from None


@dataclass(frozen=True)
class Binding:
    gateway: str
    route: str
    capability: str
    interface: str
    revision: str
    family: str
    valid_from: dt.datetime
    valid_until: dt.datetime
    model: str | None = None
    token_usage: bool = False
    consumers: dict = field(default_factory=dict)

    def __post_init__(self):
        if not all(text(v,ID) for v in (self.gateway,self.capability,self.interface,self.revision)):
            raise ValueError("invalid observation binding identity")
        if not isinstance(self.route,str) or not re.fullmatch(r"[a-zA-Z0-9_.:/-]{1,200}",self.route) or self.route=='-':
            raise ValueError("invalid native route name")
        if self.family not in ("HTTP","MODEL","MCP") or self.model is not None and (self.family!="MODEL" or not text(self.model,MODEL)):
            raise ValueError("invalid observation protocol")
        if type(self.token_usage) is not bool or self.token_usage and self.family!="MODEL":
            raise ValueError("invalid native usage opt-in")
        if not isinstance(self.valid_from,dt.datetime) or not isinstance(self.valid_until,dt.datetime) or self.valid_from.tzinfo is None or self.valid_until.tzinfo is None or self.valid_from>=self.valid_until:
            raise ValueError("invalid observation binding time window")
        if not isinstance(self.consumers,dict) or len(self.consumers)>10000 or any(not text(k,TAG) or not text(v,ID) for k,v in self.consumers.items()):
            raise ValueError("invalid trusted consumer directory")
        object.__setattr__(self,"consumers",MappingProxyType(dict(self.consumers)))


class Observations:
    def __init__(self, bindings):
        self.routes = {}
        bindings=list(bindings)
        if len(bindings)>2000:
            raise ValueError("too many observation bindings")
        for binding in bindings:
            bucket=self.routes.setdefault((binding.gateway,binding.route),[])
            for prior in bucket:
                if max(prior.valid_from,binding.valid_from)>=min(prior.valid_until,binding.valid_until):
                    continue
                if prior.family!=binding.family or prior.model is None or binding.model is None or prior.model==binding.model:
                    raise ValueError("ambiguous native route binding")
            bucket.append(binding)

    @classmethod
    def from_config(cls, rows):
        if not isinstance(rows,list):
            raise ValueError("invalid bindings")
        bindings=[]
        for row in rows:
            if not isinstance(row,dict) or row.get("policy")!="METADATA_ONLY":
                raise ValueError("only explicit metadata-only routes may use this adapter")
            entry=dict(row)
            entry.pop("policy")
            for key in ('valid_from','valid_until'):
                entry[key]=parse_time(entry.get(key), allow_future=True)
            bindings.append(Binding(**entry))
        return cls(bindings)

    def event(self, gateway, row, source_key, *, source='ACCESS', trusted_consumer=None):
        """source_key comes from the trusted log shipper cursor, NEVER X-Request-ID.

        trusted_consumer is independently asserted by the gateway/auth audit source.
        Headers such as x-mse-consumer in row are deliberately ignored.
        """
        if not text(gateway,ID) or not isinstance(source_key,str) or not re.fullmatch(r"[!-~]{1,256}",source_key):
            raise ValueError("invalid observation source")
        if not isinstance(row,dict) or source not in ('ACCESS','MCP_TOOL'):
            raise ValueError("invalid observation row")
        route=row.get('route_name')
        if not isinstance(route,str) or not (candidates:=self.routes.get((gateway,route))):
            return None
        if source=='ACCESS' and all(b.family=='MCP' for b in candidates):
            return None  # Not even POST 200 is a tool invocation.
        ai=ai_log(row) if source=='ACCESS' else {}
        start=parse_time(row.get('start_time'))
        candidates=[b for b in candidates if b.valid_from<=start<b.valid_until
                    and (b.family=='MCP')==(source=='MCP_TOOL')
                    and (b.model is None or b.model==ai.get('model'))]
        if len(candidates)!=1:
            return None
        b=candidates[0]
        duration=number(row.get('duration'),604800000)
        if duration is None or start+dt.timedelta(milliseconds=duration)>dt.datetime.now(dt.UTC)+dt.timedelta(minutes=1):
            raise ValueError('invalid duration')
        meta=dict(configurationRevisionId=b.revision,protocol=b.family,durationMs=duration)
        raw_code=row.get('response_code')
        code=number(raw_code,599)
        if raw_code in (None,'-') or code==0: code=None
        elif code is None or code<100: raise ValueError('invalid response code')
        usage=None
        if source=='MCP_TOOL':
            if row.get('method')!='tools/call':
                return None
            tool=text(row.get('tool'),TAG)
            outcome=row.get('outcome')
            if tool is None or not isinstance(outcome,str) or outcome not in OUTCOME or outcome=='RESULT' and code is not None and not 200<=code<300:
                raise ValueError('invalid tool outcome')
            meta.update(mcpTool=tool,mcpOutcome=outcome)
            status=OUTCOME[outcome]
        else:
            flags=row.get('response_flags','-')
            if not isinstance(flags,str) or not re.fullmatch(r'[-A-Z0-9,]{1,128}',flags):
                raise ValueError('invalid native flags')
            parts=set(flags.split(','))
            status=('CANCELLED' if 'DC' in parts else 'INCOMPLETE' if code is None and parts=={'-'}
                    else 'DENIED' if code in (401,403) and parts=={'-'}
                    else 'UPSTREAM_ERROR' if parts!={'-'} or not 200<=code<400 else 'SUCCEEDED')
            for native,field in [('bytes_received','requestBytes'),('bytes_sent','responseBytes')]:
                if (value:=number(row.get(native))) is not None:
                    meta[field]=value
            if b.family=='MODEL':
                if b.token_usage: meta['reportsTokens']=True
                if b.model: meta['model']=b.model
                if (first:=number(ai.get('llm_first_token_duration'),duration)) is not None:
                    meta['firstOutputMs']=first
                counts=[number(ai.get(k)) for k in ('input_token','output_token','total_token')]
                if b.token_usage and status=='SUCCEEDED' and None not in counts and counts[0]+counts[1]==counts[2]:
                    usage=dict(state='MEASURED',protocol='HIGRESS_AI_STATISTICS_V1',extractorVersion=1,inputTokens=counts[0],outputTokens=counts[1],totalTokens=counts[2])
        # A raw or unrecognized consumer never gets access to another application's record.
        app=b.consumers.get(text(trusted_consumer,TAG))
        identity='obs_'+hashlib.sha256(json.dumps([gateway,source,source_key],separators=(',',':')).encode()).hexdigest()[:40]
        return dict(eventId=identity,callId=identity,type='OBSERVATION',source='FORMAL',schemaVersion=6,
                    capabilityId=b.capability,interfaceId=b.interface,applicationId=app,
                    startedAt=start.isoformat().replace('+00:00','Z'),status=status,httpStatus=code,
                    metadata=meta,usage=usage,contentPolicy='METADATA_ONLY',captureState='NOT_REQUESTED')


def ai_log(row):
    value=row.get('ai_log')
    if isinstance(value,str) and len(value)<=8192:
        try: value=json.loads(value)
        except (ValueError,RecursionError): pass
    return value if isinstance(value,dict) else {}


def tool_outcome(response, request_id):
    """Use only at the authoritative RPC handler. Do not serialize the response or id."""
    if type(request_id) not in (str,int) or not isinstance(response,dict) or response.get('jsonrpc')!='2.0':
        return 'INCOMPLETE'
    returned=response.get('id')
    if type(returned) is not type(request_id) or returned!=request_id:
        return 'INCOMPLETE'
    if 'error' in response and 'result' not in response and isinstance(response['error'],dict):
        return 'RPC_ERROR'
    if 'error' in response or not isinstance(result:=response.get('result'),dict):
        return 'INCOMPLETE'
    flag=result.get('isError',False)
    return 'TOOL_ERROR' if flag is True else 'RESULT' if flag is False else 'INCOMPLETE'
