# 1단계: 빌드
FROM node:24-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
# 시연(compose)은 실제 서버에 붙는다. 서버 없이 화면만 볼 때는 --build-arg VITE_API_MODE=fake
ARG VITE_API_MODE=server
ENV VITE_API_MODE=$VITE_API_MODE
RUN npm run build

# 2단계: 정적 파일 제공 + /api 프록시
FROM nginx:1.27-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 80
