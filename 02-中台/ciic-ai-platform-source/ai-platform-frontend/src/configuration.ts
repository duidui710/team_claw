/** Backend configurations are JSON data; serialization also unwraps nested Vue reactive proxies. */
export function cloneConfiguration<T>(value:T):T {return JSON.parse(JSON.stringify(value)) as T}
