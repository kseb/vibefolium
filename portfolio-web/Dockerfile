FROM nginxinc/nginx-unprivileged:stable-alpine
COPY deploy/nginx.conf /etc/nginx/conf.d/default.conf
COPY dist/vibefolium-web/browser/ /usr/share/nginx/html/
EXPOSE 8080
