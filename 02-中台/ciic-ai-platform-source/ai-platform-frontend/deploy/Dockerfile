# An approved Nginx base with /docker-entrypoint.sh and envsubst is required.
ARG WEB_IMAGE
FROM ${WEB_IMAGE}
ARG WEB_UID=101
ARG WEB_GID=101
COPY dist/ /usr/share/nginx/html/
COPY deploy/nginx.conf.template /etc/nginx/templates/default.conf.template
COPY deploy/nginx-main.conf /etc/nginx/nginx.conf
COPY deploy/entrypoint.sh /usr/local/bin/platform-entrypoint.sh
ENV NGINX_ENVSUBST_OUTPUT_DIR=/tmp/nginx-conf
ENV NGINX_ENVSUBST_FILTER=PLATFORM_BACKEND_ORIGIN
USER ${WEB_UID}:${WEB_GID}
ENTRYPOINT ["/bin/sh","/usr/local/bin/platform-entrypoint.sh"]
CMD ["nginx","-g","daemon off;"]
EXPOSE 8080
