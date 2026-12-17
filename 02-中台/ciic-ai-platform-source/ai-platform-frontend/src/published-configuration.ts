type InterfaceIdentity = { interfaceId?: string; key?: string };

export function publishedConfigurationLink(row: { platformConfiguration?: InterfaceIdentity & { capabilityId?: string } }) {
 const config = row.platformConfiguration;
 if (!config?.capabilityId || !config.interfaceId) return undefined;
 return {path:`/manage/${encodeURIComponent(config.capabilityId)}`, query:{interface:config.interfaceId}};
}

export function entryRevision(explicit: string, target: string, active: string | undefined, latest: string | undefined) {
 return explicit || (target ? active : latest);
}

export function interfaceIndex(interfaces: InterfaceIdentity[], target?: InterfaceIdentity) {
 if (target?.interfaceId) return interfaces.findIndex(item=>item.interfaceId===target.interfaceId);
 if (target?.key) return interfaces.findIndex(item=>item.key===target.key);
 return interfaces.length ? 0 : -1;
}
