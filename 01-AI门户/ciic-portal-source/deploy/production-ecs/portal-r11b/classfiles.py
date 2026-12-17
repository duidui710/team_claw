from pathlib import Path
classes=Path('mateclaw-server/target/classes')
prefixes=['failover/AvailableProviderPool','failover/ProviderInitProbe','failover/ProbeResult',
          'failover/probe/OpenAiCompatibleListModelsProbe','model/TestResult','service/ModelDiscoveryService']
def overlays():
    result={}
    for relative in ['llm/'+p for p in prefixes]+['wiki/WikiProperties','wiki/service/WikiProcessingService','wiki/controller/WikiController','wiki/service/WikiPdfUploadService','tool/document/GeneratedFileCache','channel/web/ChatController']:
        stem=classes/'vip/mate'/relative
        for f in [stem.with_suffix('.class'),*sorted(stem.parent.glob(stem.name+'$*.class'))]:
            content=f.read_bytes()
            assert content[:4]==b'\xca\xfe\xba\xbe' and int.from_bytes(content[6:8],'big')<=65
            result['app/BOOT-INF/classes/'+f.relative_to(classes).as_posix()]=content
    assert any(x.endswith('/ProviderInitProbe$Run.class') for x in result)
    assert any(x.endswith('/WikiProcessingService$ExtractionStopped.class') for x in result)
    return result
