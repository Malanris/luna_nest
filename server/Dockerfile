FROM python:3.12-slim-bookworm
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY api.py otp.html records.sql nearby.py nearby_data.py nearby_registry.py brand_logo_catalog.py brand_logo_catalog_data.py logo_registry.py /app/
COPY nearby-data/ /app/nearby-data/
USER 65532:65532
EXPOSE 8000
CMD ["uvicorn", "api:app", "--host", "0.0.0.0", "--port", "8000", "--proxy-headers", "--forwarded-allow-ips", "*", "--no-access-log"]
